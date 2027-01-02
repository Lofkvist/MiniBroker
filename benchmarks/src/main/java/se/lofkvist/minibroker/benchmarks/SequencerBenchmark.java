package se.lofkvist.minibroker.benchmarks;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import se.lofkvist.minibroker.engine.MatchingEngine;
import se.lofkvist.minibroker.engine.OrderBook.BookSnapshot;
import se.lofkvist.minibroker.engine.OrderBook.PriceLevel;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Sequencer;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.journal.JournalReader;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// Sequencer, journal and engine together: one operation is one order, from submit until
// it is on disk and matched. HTTP and PostgreSQL are not included.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 4)
@Fork(3)
public class SequencerBenchmark {

    private static final int BATCH = 2_000;

    private final AtomicLong nextOrderId = new AtomicLong(1);

    private Path journalPath;
    private JournalWriter journal;
    private MatchingEngine engine;
    private Sequencer sequencer;

    // Customers sending orders at the same time.
    @State(Scope.Benchmark)
    public static class Customers {
        @Param({"1", "8", "64"})
        public int customers;

        private final long[] latencies = new long[BATCH];
        private ExecutorService threads;

        @Setup(Level.Trial)
        public void start() {
            threads = Executors.newFixedThreadPool(customers);
        }

        @TearDown(Level.Trial)
        public void stop() {
            threads.shutdown();
        }
    }

    @Setup(Level.Trial)
    public void open() throws IOException {
        journalPath = BenchmarkFiles.create("sequencer");
        journal = new JournalWriter(journalPath);
        engine = new MatchingEngine();
        sequencer = new Sequencer(journal, engine, 1);
    }

    // Orders per millisecond of wall-clock time: the batch is done when its last order is.
    // OrderLatency adds the time each order took, including the wait for other customers.
    // A customer sends the next order when the previous one is done, so this is the
    // latency at full load, not at a fixed order rate.
    // BATCH must stay the same to compare with the baseline, whose sequencer had an unfair
    // lock: there, the batch size decided the longest wait.
    //
    // Not JMH's @Threads, which adds up a rate per thread: threads that starve behind the
    // sequencer then make the sum higher than the number of orders processed.
    @Benchmark
    @OperationsPerInvocation(BATCH)
    public void submit(Customers customers) throws InterruptedException, ExecutionException {
        AtomicInteger next = new AtomicInteger();
        Callable<Void> customer = () -> {
            for (int i = next.getAndIncrement(); i < BATCH; i = next.getAndIncrement()) {
                long start = System.nanoTime();
                submitNext();
                customers.latencies[i] = System.nanoTime() - start;
            }
            return null;
        };
        for (Future<Void> done : customers.threads.invokeAll(Collections.nCopies(customers.customers, customer))) {
            done.get();
        }
        OrderLatency.record(customers.latencies);
    }

    // Sells and buys in turn at one price, so every order trades sooner or later and only
    // orders submitted at the same moment can rest.
    private void submitNext() throws IOException {
        long orderId = nextOrderId.getAndIncrement();
        Side side = orderId % 2 == 1 ? Side.SELL : Side.BUY;
        sequencer.submit(BenchmarkOrders.order(orderId, side, OrderType.LIMIT, BenchmarkOrders.PRICE));
    }

    // Every submitted order must be in the journal, and the book must have stayed small.
    @TearDown(Level.Trial)
    public void verifyAndDelete() throws IOException {
        sequencer.close();
        journal.close();
        long submitted = nextOrderId.get() - 1;
        int records = JournalReader.readAll(journalPath).size();
        Files.delete(journalPath);
        if (records != submitted) {
            throw new IllegalStateException("Expected " + submitted + " records in the journal, was " + records);
        }
        BookSnapshot book = engine.snapshot(BenchmarkOrders.SYMBOL);
        long resting = (quantity(book.bids()) + quantity(book.asks())) / BenchmarkOrders.QUANTITY;
        if (resting > 64) {
            throw new IllegalStateException("Expected at most 64 resting orders, was " + resting);
        }
    }

    private static long quantity(List<PriceLevel> levels) {
        return levels.stream().mapToLong(PriceLevel::quantity).sum();
    }
}
