package se.lofkvist.minibroker.benchmarks;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import se.lofkvist.minibroker.engine.MatchingEngine;
import se.lofkvist.minibroker.engine.Trade;
import se.lofkvist.minibroker.engine.journal.JournalRecord;

// The matching engine alone on a mixed flow (see OrderFlow). The time is per input,
// averaged over the mix. Each invocation replays the whole flow against a newly filled
// book; filling it is not timed. An invocation takes milliseconds, so the per-invocation
// setup does not distort the time.
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(5)
public class OrderFlowBenchmark {

    private static final int INPUTS = 100_000;
    private static final long SEED = 42;

    private OrderFlow flow;
    private MatchingEngine engine;
    private long trades;

    @Setup(Level.Trial)
    public void generateFlow() {
        flow = OrderFlow.generate(SEED, INPUTS);
    }

    @Setup(Level.Invocation)
    public void fillBook() {
        engine = new MatchingEngine();
        for (JournalRecord input : flow.prefill()) {
            engine.processOrder(OrderFlow.toOrder((JournalRecord.NewOrder) input));
        }
        trades = 0;
    }

    @Benchmark
    @OperationsPerInvocation(INPUTS)
    public void mixedFlow(Blackhole blackhole) {
        for (JournalRecord input : flow.inputs()) {
            switch (input) {
                case JournalRecord.NewOrder o -> {
                    List<Trade> result = engine.processOrder(OrderFlow.toOrder(o));
                    trades += result.size();
                    blackhole.consume(result);
                }
                case JournalRecord.Cancel c -> blackhole.consume(engine.cancel(c.symbol(), c.orderId()));
            }
        }
    }

    @TearDown(Level.Invocation)
    public void requireExpectedTrades() {
        if (trades != flow.trades()) {
            throw new IllegalStateException("Expected " + flow.trades() + " trades, was " + trades);
        }
    }
}
