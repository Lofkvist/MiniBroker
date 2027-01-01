package se.lofkvist.minibroker.benchmarks;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.IterationParams;
import org.openjdk.jmh.profile.InternalProfiler;
import org.openjdk.jmh.results.IterationResult;
import org.openjdk.jmh.results.Result;
import org.openjdk.jmh.results.ResultRole;
import org.openjdk.jmh.results.SampleTimeResult;
import org.openjdk.jmh.util.SampleBuffer;

// Adds the latency of single orders, as "latency", to a benchmark whose operation is a
// whole batch. JMH can only time the batch, but it lets a profiler add results, and
// stores and merges these like its own samples. Every order is recorded, so the slowest
// ones cannot be missed.
//
// Not thread-safe: the benchmark records a batch after its last order is done.
public final class OrderLatency implements InternalProfiler {

    // Static because JMH creates the profiler itself.
    private static SampleBuffer samples = new SampleBuffer();

    static void record(long[] nanos) {
        for (long value : nanos) {
            samples.add(value);
        }
    }

    @Override
    public void beforeIteration(BenchmarkParams benchmark, IterationParams iteration) {
        samples = new SampleBuffer();
    }

    // No result from benchmarks that record nothing.
    @Override
    public Collection<? extends Result> afterIteration(BenchmarkParams benchmark, IterationParams iteration,
            IterationResult result) {
        if (samples.count() == 0) {
            return List.of();
        }
        return List.of(new SampleTimeResult(ResultRole.SECONDARY, "latency", samples, TimeUnit.MILLISECONDS));
    }

    @Override
    public String getDescription() {
        return "Latency of single orders in a batch";
    }
}
