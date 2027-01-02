package se.lofkvist.minibroker.engine;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;

import se.lofkvist.minibroker.engine.journal.JournalRecord;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// Single entry point to the matching engine. Every input gets the next sequence number
// and is journaled before the engine processes it, so the journal and the engine see
// the same inputs in the same order.
//
// Group commit: callers queue their input and wait, and one thread takes everything that
// is waiting, journals it with a single flush, and then processes it in sequence order.
// Inputs that arrive during a flush form the next group, so groups grow with the load
// and a lone input never waits for others.
//
// If a journal append fails, the file may end in a torn group and it is unknown which
// inputs a restart will find, so the sequencer stops accepting input. An input the
// journal or the engine would reject is an IllegalArgumentException instead: it is
// checked before anything is written, gets no sequence number, and neither the rest of
// its group nor the sequencer is affected.
//
// Only the sequencer may call the engine's processOrder and cancel: its single thread is
// what keeps a result's status and remaining consistent with its trades. The exception
// is Replay, which runs before the sequencer exists.
public class Sequencer implements AutoCloseable {

    // The engine's answer to one input.
    public sealed interface Result permits OrderResult, CancelResult {
        long sequence();
    }

    // status and remaining as matching left the order: once it rests, a later input can
    // fill or cancel it.
    public record OrderResult(long sequence, List<Trade> trades, OrderStatus status, long remaining)
            implements Result {
    }

    public record CancelResult(long sequence, OptionalLong cancelledQuantity) implements Result {
    }

    // One caller's input. answer is completed exactly once, by the sequencer's thread.
    private sealed interface Input permits SubmitInput, CancelInput {
        CompletableFuture<Result> answer();
    }

    private record SubmitInput(Order order, CompletableFuture<Result> answer) implements Input {
    }

    private record CancelInput(String symbol, long orderId, CompletableFuture<Result> answer) implements Input {
    }

    // An input that passed every check, with the record that holds its sequence number.
    private record Accepted(Input input, JournalRecord record) {
    }

    // Bounds how long a group takes to write and process.
    static final int MAX_GROUP = 1_000;

    // Queued last by close(), to end the thread after the inputs before it.
    private static final Input CLOSE = new CancelInput("", 0, new CompletableFuture<>());

    private final JournalWriter journal;
    private final MatchingEngine engine;
    private final Thread thread;

    private final BlockingQueue<Input> queue = new LinkedBlockingQueue<>();
    // Null while running. Guarded by queue, so nothing is queued after the thread has
    // emptied the queue for the last time.
    private String stopReason;

    // Used only by the sequencer's thread.
    private long nextSequence;

    // nextSequence is 1 for an empty journal, otherwise one past the last journaled record.
    // The journal must stay open until the sequencer is closed.
    public Sequencer(JournalWriter journal, MatchingEngine engine, long nextSequence) {
        this.journal = journal;
        this.engine = engine;
        this.nextSequence = nextSequence;
        this.thread = new Thread(this::run, "sequencer");
        // A sequencer that is never closed must not keep the JVM alive.
        this.thread.setDaemon(true);
        this.thread.start();
    }

    // Returns when the order is on disk and matched.
    public OrderResult submit(Order order) throws IOException {
        return (OrderResult) enqueueAndWait(new SubmitInput(order, new CompletableFuture<>()));
    }

    // The cancel is journaled even if the engine finds no resting order, since replay
    // must see every input the engine saw.
    public CancelResult cancel(String symbol, long orderId) throws IOException {
        return (CancelResult) enqueueAndWait(new CancelInput(symbol, orderId, new CompletableFuture<>()));
    }

    // Processes the inputs already waiting, then stops. Does not close the journal.
    @Override
    public void close() {
        synchronized (queue) {
            if (stopReason == null) {
                stopReason = "Sequencer is closed";
                queue.add(CLOSE);
            }
        }
        try {
            thread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---- Callers' threads -------------------------------------------------------

    private Result enqueueAndWait(Input input) throws IOException {
        synchronized (queue) {
            if (stopReason != null) {
                throw new IllegalStateException(stopReason);
            }
            queue.add(input);
        }
        try {
            // Not interruptible: the input may already be journaled, and a caller that
            // gave up would never book its result.
            return input.answer().join();
        } catch (CompletionException e) {
            switch (e.getCause()) {
                // A new exception for each caller, since a whole group shares the cause.
                case IOException cause -> throw new IOException("Journal write failed", cause);
                case RuntimeException cause -> throw cause;
                default -> throw e;
            }
        }
    }

    // ---- The sequencer's thread -------------------------------------------------

    private void run() {
        List<Input> group = new ArrayList<>();
        try {
            while (!group.contains(CLOSE)) {
                group.clear();
                group.add(queue.take());
                queue.drainTo(group, MAX_GROUP - 1);
                process(group);
            }
        } catch (IOException e) {
            stop("Sequencer stopped after a failed journal write; restart to replay and reconcile", group, e);
        } catch (Throwable e) {
            // Whatever it was, no caller may be left waiting for a thread that is gone.
            String reason = "Sequencer stopped after an unexpected error; restart to replay and reconcile";
            stop(reason, group, new IllegalStateException(reason, e));
        }
    }

    // Throws IOException, before the engine has seen any of the group, if the append fails.
    private void process(List<Input> group) throws IOException {
        List<Accepted> accepted = accept(group);
        if (accepted.isEmpty()) {
            return;
        }
        journal.append(accepted.stream().map(Accepted::record).toList());
        nextSequence += accepted.size();

        for (Accepted next : accepted) {
            try {
                next.input().answer().complete(apply(next));
            } catch (RuntimeException e) {
                // A bug in the engine. The rest of the group is journaled and must still
                // be processed.
                next.input().answer().completeExceptionally(e);
            }
        }
    }

    // Checks each input and gives the accepted ones their sequence numbers; the others are
    // answered with their exception.
    private List<Accepted> accept(List<Input> group) {
        List<Accepted> accepted = new ArrayList<>(group.size());
        // The engine only knows the orders of earlier groups.
        Set<Long> orderIds = new HashSet<>();
        for (Input input : group) {
            if (input == CLOSE) {
                continue;
            }
            try {
                JournalRecord record = toRecord(input, nextSequence + accepted.size());
                JournalWriter.validate(record);
                if (input instanceof SubmitInput submit) {
                    engine.validate(submit.order());
                    if (!orderIds.add(submit.order().orderId())) {
                        throw new IllegalArgumentException("Order " + submit.order().orderId()
                                + " is already being placed");
                    }
                }
                accepted.add(new Accepted(input, record));
            } catch (RuntimeException e) {
                input.answer().completeExceptionally(e);
            }
        }
        return accepted;
    }

    private static JournalRecord toRecord(Input input, long sequence) {
        return switch (input) {
            case SubmitInput(Order order, var answer) -> new JournalRecord.NewOrder(sequence, order.orderId(),
                    order.accountId(), order.clientOrderId(), order.symbol(), order.side(), order.orderType(),
                    order.price(), order.quantity(), order.createdAt());
            case CancelInput(String symbol, long orderId, var answer) ->
                new JournalRecord.Cancel(sequence, symbol, orderId);
        };
    }

    private Result apply(Accepted accepted) {
        long sequence = accepted.record().sequence();
        return switch (accepted.input()) {
            case SubmitInput(Order order, var answer) -> {
                List<Trade> trades = engine.processOrder(order);
                yield new OrderResult(sequence, trades, order.status(), order.remaining());
            }
            case CancelInput(String symbol, long orderId, var answer) ->
                new CancelResult(sequence, engine.cancel(symbol, orderId));
        };
    }

    // Answers everyone still waiting: the group with what went wrong, and those behind it
    // as if they had come after the stop. Already answered inputs keep their answer.
    private void stop(String reason, List<Input> group, Exception failure) {
        List<Input> behind = new ArrayList<>();
        synchronized (queue) {
            stopReason = reason;
            queue.drainTo(behind);
        }
        group.forEach(input -> input.answer().completeExceptionally(failure));
        behind.forEach(input -> input.answer().completeExceptionally(new IllegalStateException(reason)));
    }
}
