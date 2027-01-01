package se.lofkvist.minibroker.benchmarks;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;

import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.results.format.ResultFormatFactory;
import org.openjdk.jmh.results.format.ResultFormatType;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.ChainedOptionsBuilder;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

// Runs the benchmarks and stores the results in the results directory:
//   results.json      everything JMH measured, including every iteration and histogram
//   results.csv       one row per benchmark, for a spreadsheet
//   environment.json  the commit and the machine
//
// Arguments, given by run.sh: label, include regex, quick (true or false), results
// directory, directory for the files the benchmarks write.
public final class BenchmarkRunner {

    private BenchmarkRunner() {
    }

    public static void main(String[] args) throws IOException, RunnerException {
        String label = args[0];
        boolean quick = Boolean.parseBoolean(args[2]);
        Path directory = Path.of(args[3]);
        Path dataDirectory = Files.createDirectories(Path.of(args[4]));

        ChainedOptionsBuilder options = new OptionsBuilder()
                .include(args[1])
                // A failed check in a benchmark stops the run, so no results are stored.
                .shouldFailOnError(true)
                // Fixed, because the JVM otherwise picks both from the size of the machine.
                .jvmArgsAppend("-Xms1g", "-Xmx1g", "-XX:+UseG1GC",
                        "-D" + BenchmarkFiles.DIRECTORY_PROPERTY + "=" + dataDirectory)
                .addProfiler(GCProfiler.class)
                .addProfiler(OrderLatency.class);
        if (quick) {
            options.forks(1).warmupIterations(1).warmupTime(TimeValue.seconds(1))
                    .measurementIterations(1).measurementTime(TimeValue.seconds(1));
        }

        Environment environment = new Environment(label, dataDirectory);
        Collection<RunResult> results = new Runner(options.build()).run();
        environment.put("finishedAt", Instant.now().toString());
        environment.put("loadAverageAfter",
                String.valueOf(ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage()));

        Files.createDirectories(directory);
        write(results, ResultFormatType.JSON, directory.resolve("results.json"));
        write(results, ResultFormatType.CSV, directory.resolve("results.csv"));
        environment.write(directory.resolve("environment.json"));
    }

    private static void write(Collection<RunResult> results, ResultFormatType format, Path file) throws IOException {
        try (PrintStream out = new PrintStream(Files.newOutputStream(file))) {
            ResultFormatFactory.getInstance(format, out).writeOut(results);
        }
    }
}
