package se.lofkvist.minibroker.benchmarks;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

import com.sun.management.OperatingSystemMXBean;

// Describes the code and the machine a result came from, since a result means nothing
// without them. A value that cannot be read is "unknown", never left out.
final class Environment {

    private static final String UNKNOWN = "unknown";

    private final Map<String, String> values = new LinkedHashMap<>();

    Environment(String label, Path dataDirectory) throws IOException {
        OperatingSystemMXBean system = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);

        values.put("label", label);
        values.put("startedAt", Instant.now().toString());
        // Known only outside the container, so run.sh passes them in.
        values.put("gitCommit", variable("BENCHMARK_GIT_COMMIT"));
        // Empty when the measured code is exactly the commit above.
        values.put("uncommittedFiles", variable("BENCHMARK_UNCOMMITTED_FILES"));
        values.put("machine", variable("BENCHMARK_MACHINE"));
        // "Docker Desktop" means Linux in a virtual machine, not directly on the hardware.
        values.put("dockerHost", variable("BENCHMARK_DOCKER_HOST"));
        values.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        values.put("architecture", System.getProperty("os.arch"));
        values.put("cpu", cpu());
        values.put("processors", String.valueOf(system.getAvailableProcessors()));
        values.put("memoryBytes", String.valueOf(system.getTotalMemorySize()));
        values.put("fileSystem", Files.getFileStore(dataDirectory).type());
        values.put("java", System.getProperty("java.vendor") + " " + System.getProperty("java.runtime.version"));
        values.put("loadAverageBefore", String.valueOf(system.getSystemLoadAverage()));
    }

    void put(String name, String value) {
        values.put(name, value);
    }

    void write(Path file) throws IOException {
        Files.writeString(file, values.entrySet().stream()
                .map(entry -> "  " + quote(entry.getKey()) + ": " + quote(entry.getValue()))
                .collect(Collectors.joining(",\n", "{\n", "\n}\n")));
    }

    private static String quote(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                .replace("\t", "\\t") + '"';
    }

    private static String variable(String name) {
        String value = System.getenv(name);
        return value == null ? UNKNOWN : value;
    }

    // ARM processors have no "model name" line.
    private static String cpu() throws IOException {
        return Files.readAllLines(Path.of("/proc/cpuinfo")).stream()
                .filter(line -> line.startsWith("model name"))
                .map(line -> line.substring(line.indexOf(':') + 1).strip())
                .findFirst().orElse(UNKNOWN);
    }
}
