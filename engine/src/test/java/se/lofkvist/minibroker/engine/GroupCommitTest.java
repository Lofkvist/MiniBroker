package se.lofkvist.minibroker.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import se.lofkvist.minibroker.engine.journal.JournalReader;
import se.lofkvist.minibroker.engine.journal.JournalRecord;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// Several callers at once. Every test gets its own sequencer and a journal whose flushes
// the test can hold back, to decide exactly which inputs are waiting when a group is taken.
// The timeout turns a caller that is never answered into a failure.
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class GroupCommitTest {

    private static final Instant CREATED_AT = Instant.ofEpochSecond(1_765_000_000L);
    private static final String SYMBOL = "VOLV-B";

    @TempDir
    Path dir;

    private Path journalPath;
    private HeldJournal journal;
    private MatchingEngine engine;
    private Sequencer sequencer;

    // Each append waits for a permit, and records the size of its group.
    private static final class HeldJournal extends JournalWriter {
        private final Semaphore permits = new Semaphore(0);
        private final Semaphore started = new Semaphore(0);
        private final List<Integer> groupSizes = new CopyOnWriteArrayList<>();
        private volatile boolean broken;

        HeldJournal(Path path) throws IOException {
            super(path);
        }

        @Override
        public void append(List<JournalRecord> group) throws IOException {
            started.release();
            permits.acquireUninterruptibly();
            if (broken) {
                throw new IOException("Disk failure");
            }
            super.append(group);
            groupSizes.add(group.size());
        }

        void holdNothing() {
            permits.release(1_000_000);
        }
    }

    // A caller on its own thread.
    private record Caller<T>(Thread thread, FutureTask<T> task) {

        static <T> Caller<T> start(Callable<T> call) {
            FutureTask<T> task = new FutureTask<>(call);
            return new Caller<>(Thread.ofVirtual().start(task), task);
        }

        // Queued its input and sleeps until the answer.
        void awaitWaiting() throws InterruptedException {
            while (thread.getState() != Thread.State.WAITING) {
                assertFalse(task.isDone(), "Answered too early");
                Thread.sleep(1);
            }
        }

        T result() throws Exception {
            return task.get(30, TimeUnit.SECONDS);
        }

        Throwable failure() {
            return assertThrows(ExecutionException.class, () -> task.get(30, TimeUnit.SECONDS)).getCause();
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        journalPath = dir.resolve("journal.bin");
        journal = new HeldJournal(journalPath);
        engine = new MatchingEngine();
        sequencer = new Sequencer(journal, engine, 1);
    }

    @AfterEach
    void tearDown() throws IOException {
        journal.holdNothing();
        sequencer.close();
        journal.close();
    }

    // ---- Groups -----------------------------------------------------------------

    @Test
    void inputsThatArriveDuringAFlushShareTheNextOne() throws Exception {
        List<Caller<Sequencer.OrderResult>> callers = new ArrayList<>();
        callers.add(submitDuringFlush(1));
        for (long orderId = 2; orderId <= 6; orderId++) {
            callers.add(submitAndWait(orderId));
        }
        journal.holdNothing();

        for (int i = 0; i < callers.size(); i++) {
            assertEquals(i + 1, callers.get(i).result().sequence());
        }
        assertEquals(List.of(1, 5), journal.groupSizes);
    }

    @Test
    void groupLargerThanTheLimitIsSplit() throws Exception {
        List<Caller<Sequencer.OrderResult>> callers = new ArrayList<>();
        callers.add(submitDuringFlush(1));
        for (long orderId = 2; orderId <= Sequencer.MAX_GROUP + 4; orderId++) {
            callers.add(submitAndWait(orderId));
        }
        journal.holdNothing();

        for (Caller<Sequencer.OrderResult> caller : callers) {
            caller.result();
        }
        assertEquals(List.of(1, Sequencer.MAX_GROUP, 3), journal.groupSizes);
    }

    @Test
    void noOrderOfAGroupIsMatchedBeforeTheGroupIsOnDisk() throws Exception {
        submitDuringFlush(1);
        Caller<Sequencer.OrderResult> second = submitAndWait(2);
        Caller<Sequencer.OrderResult> third = submitAndWait(3);

        assertNull(engine.bestBid(SYMBOL));
        journal.permits.release();
        // The second append has started, so the first group is processed.
        journal.started.acquire();
        assertEquals(1, engine.snapshot(SYMBOL).bids().getFirst().quantity());
        assertFalse(second.task().isDone());
        assertFalse(third.task().isDone());

        journal.holdNothing();
        second.result();
        third.result();
        assertEquals(3, engine.snapshot(SYMBOL).bids().getFirst().quantity());
    }

    @Test
    void cancelInTheSameGroupAsItsOrderCancelsIt() throws Exception {
        submitDuringFlush(1);
        submitAndWait(2);
        Caller<Sequencer.CancelResult> cancel = Caller.start(() -> sequencer.cancel(SYMBOL, 2));
        cancel.awaitWaiting();
        journal.holdNothing();

        assertEquals(1, cancel.result().cancelledQuantity().orElseThrow());
        assertEquals(List.of(1, 2), journal.groupSizes);
    }

    // ---- Rejected inputs --------------------------------------------------------

    @Test
    void rejectedInputDoesNotAffectTheRestOfItsGroup() throws Exception {
        submitDuringFlush(1);
        Caller<Sequencer.OrderResult> before = submitAndWait(2);
        Caller<Sequencer.OrderResult> noQuantity = submitAndWait(bid(3, 10, 0));
        Caller<Sequencer.CancelResult> tooLong = Caller.start(
                () -> sequencer.cancel("S".repeat(JournalWriter.MAX_STRING_BYTES + 1), 1));
        tooLong.awaitWaiting();
        Caller<Sequencer.OrderResult> after = submitAndWait(4);
        journal.holdNothing();

        assertInstanceOf(IllegalArgumentException.class, noQuantity.failure());
        assertInstanceOf(IllegalArgumentException.class, tooLong.failure());
        // No gap: the journal reader would refuse one.
        assertEquals(2, before.result().sequence());
        assertEquals(3, after.result().sequence());
        assertEquals(3, JournalReader.readAll(journalPath).size());
    }

    @Test
    void secondOrderWithTheSameIdInAGroupIsRejected() throws Exception {
        submitDuringFlush(1);
        Caller<Sequencer.OrderResult> first = submitAndWait(2);
        Caller<Sequencer.OrderResult> duplicate = submitAndWait(2);
        journal.holdNothing();

        assertEquals(2, first.result().sequence());
        assertInstanceOf(IllegalArgumentException.class, duplicate.failure());
        assertEquals(2, JournalReader.readAll(journalPath).size());
    }

    // ---- Stopping ---------------------------------------------------------------

    @Test
    void failedFlushFailsItsWholeGroupAndEveryoneBehindIt() throws Exception {
        submitDuringFlush(1);
        Caller<Sequencer.OrderResult> second = submitAndWait(2);
        Caller<Sequencer.OrderResult> third = submitAndWait(3);
        journal.permits.release();
        journal.started.acquire();
        Caller<Sequencer.OrderResult> behind = submitAndWait(4);
        journal.broken = true;
        journal.holdNothing();

        assertInstanceOf(IOException.class, second.failure());
        assertInstanceOf(IOException.class, third.failure());
        assertInstanceOf(IllegalStateException.class, behind.failure());
        assertThrows(IllegalStateException.class, () -> sequencer.submit(bid(5, 10, 1)));
        // Only the first order, which was on disk before the failure.
        assertEquals(1, engine.snapshot(SYMBOL).bids().getFirst().quantity());
    }

    @Test
    void closeAnswersTheWaitingInputsAndRejectsNewOnes() throws Exception {
        Caller<Sequencer.OrderResult> first = submitDuringFlush(1);
        Caller<Sequencer.OrderResult> second = submitAndWait(2);
        journal.holdNothing();
        sequencer.close();

        assertEquals(1, first.result().sequence());
        assertEquals(2, second.result().sequence());
        assertThrows(IllegalStateException.class, () -> sequencer.submit(bid(3, 10, 1)));
    }

    // ---- Under load -------------------------------------------------------------

    // What recovery depends on: whatever the grouping, replaying the journal gives every
    // caller's result again, with the same sequence numbers and trades.
    @Test
    void replayGivesEveryCallersResultAgain() throws Exception {
        journal.holdNothing();
        int callers = 32;
        int inputsPerCaller = 150;
        AtomicLong nextOrderId = new AtomicLong(1);
        List<Caller<List<Sequencer.Result>>> running = new ArrayList<>();
        for (int caller = 0; caller < callers; caller++) {
            long accountId = caller + 1;
            running.add(Caller.start(() -> {
                List<Sequencer.Result> results = new ArrayList<>();
                for (int i = 0; i < inputsPerCaller; i++) {
                    long orderId = nextOrderId.getAndIncrement();
                    if (i % 5 == 4) {
                        results.add(sequencer.cancel(SYMBOL, orderId - 40));
                    } else {
                        Side side = orderId % 2 == 0 ? Side.BUY : Side.SELL;
                        results.add(sequencer.submit(order(orderId, accountId, side, 100 + orderId % 3, 1 + i % 7)));
                    }
                }
                return results;
            }));
        }
        List<Sequencer.Result> results = new ArrayList<>();
        for (Caller<List<Sequencer.Result>> caller : running) {
            results.addAll(caller.result());
        }
        results.sort(Comparator.comparingLong(Sequencer.Result::sequence));

        assertEquals(LongStream.rangeClosed(1, callers * inputsPerCaller).boxed().toList(),
                results.stream().map(Sequencer.Result::sequence).toList());
        assertEquals(results, Replay.run(JournalReader.readAll(journalPath), new MatchingEngine()));
        assertTrue(journal.groupSizes.size() < results.size() / 2, "Groups: " + journal.groupSizes.size());
    }

    // ---- Helpers ----------------------------------------------------------------

    // Returns when the order's own flush has started, so later inputs go to the next group.
    private Caller<Sequencer.OrderResult> submitDuringFlush(long orderId) throws InterruptedException {
        Caller<Sequencer.OrderResult> caller = submitAndWait(orderId);
        journal.started.acquire();
        return caller;
    }

    private Caller<Sequencer.OrderResult> submitAndWait(long orderId) throws InterruptedException {
        return submitAndWait(bid(orderId, 10, 1));
    }

    private Caller<Sequencer.OrderResult> submitAndWait(Order order) throws InterruptedException {
        Caller<Sequencer.OrderResult> caller = Caller.start(() -> sequencer.submit(order));
        caller.awaitWaiting();
        return caller;
    }

    private static Order bid(long orderId, long accountId, long quantity) {
        return order(orderId, accountId, Side.BUY, 100, quantity);
    }

    private static Order order(long orderId, long accountId, Side side, long price, long quantity) {
        return new Order(orderId, accountId, "c-" + orderId, SYMBOL, side, OrderType.LIMIT, price, quantity,
                quantity, OrderStatus.NEW, CREATED_AT);
    }
}
