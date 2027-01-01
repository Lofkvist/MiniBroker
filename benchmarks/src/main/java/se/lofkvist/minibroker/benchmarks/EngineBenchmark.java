package se.lofkvist.minibroker.benchmarks;

import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import se.lofkvist.minibroker.engine.MatchingEngine;
import se.lofkvist.minibroker.engine.OrderBook.BookSnapshot;
import se.lofkvist.minibroker.engine.OrderBook.PriceLevel;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.Trade;

// The matching engine alone, in memory, one thread. Each operation is a pair of engine
// calls that leaves the book the same size, so the book cannot grow during a run and
// every operation measures the same work. Creating the orders is included.
//
// Average time only: one operation is close to the resolution of the system clock, so
// percentiles of single operations would mostly show the clock.
//
// Many forks, because placeAndCancel in a long queue settles at a different speed in
// some JVMs (267 or 445 ns): more iterations in one JVM would not show it.
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(10)
public class EngineBenchmark {

    private static final int LEVELS = 100;
    private static final long BEST_ASK = BenchmarkOrders.PRICE;
    private static final long BEST_BID = BEST_ASK - 1;

    @Param({"10", "1000"})
    public int ordersPerLevel;

    private MatchingEngine engine;
    private long nextOrderId;

    @Setup(Level.Trial)
    public void fillBook() {
        engine = new MatchingEngine();
        nextOrderId = 1;
        for (int level = 0; level < LEVELS; level++) {
            for (int i = 0; i < ordersPerLevel; i++) {
                engine.processOrder(BenchmarkOrders.order(nextOrderId++, Side.BUY, OrderType.LIMIT,
                        BEST_BID - level));
                engine.processOrder(BenchmarkOrders.order(nextOrderId++, Side.SELL, OrderType.LIMIT,
                        BEST_ASK + level));
            }
        }
        requireFullBook();
    }

    // The new order is last in its queue, and cancel searches from the front: the
    // slowest cancel for this queue length.
    @Benchmark
    public OptionalLong placeAndCancel() {
        long orderId = nextOrderId++;
        engine.processOrder(BenchmarkOrders.order(orderId, Side.BUY, OrderType.LIMIT, BEST_BID));
        return engine.cancel(BenchmarkOrders.SYMBOL, orderId);
    }

    // The sell joins the back of the best ask; the buy fills the order at the front.
    @Benchmark
    public void placeAndTrade(Blackhole blackhole) {
        engine.processOrder(BenchmarkOrders.order(nextOrderId++, Side.SELL, OrderType.LIMIT, BEST_ASK));
        List<Trade> trades = engine.processOrder(
                BenchmarkOrders.order(nextOrderId++, Side.BUY, OrderType.IOC, BEST_ASK));
        blackhole.consume(trades);
    }

    // Fails the run if the operations did not do what the comments above claim.
    @TearDown(Level.Iteration)
    public void requireFullBook() {
        BookSnapshot book = engine.snapshot(BenchmarkOrders.SYMBOL);
        requireFull(book.bids());
        requireFull(book.asks());
    }

    private void requireFull(List<PriceLevel> levels) {
        long expected = ordersPerLevel * BenchmarkOrders.QUANTITY;
        if (levels.size() != LEVELS || levels.stream().anyMatch(level -> level.quantity() != expected)) {
            throw new IllegalStateException("The book changed size during the benchmark: " + levels);
        }
    }
}
