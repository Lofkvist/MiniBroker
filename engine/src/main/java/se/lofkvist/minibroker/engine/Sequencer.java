package se.lofkvist.minibroker.engine;

import java.io.IOException;
import java.util.List;
import java.util.OptionalLong;

import se.lofkvist.minibroker.engine.journal.JournalRecord;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// Single entry point to the matching engine. Every input gets the next sequence number
// and is journaled before the engine processes it, so the journal and the engine see
// the same inputs in the same order.
//
// If a journal append fails, the file may end in a torn record and the engine's state
// is uncertain, so the sequencer stops accepting input. An input the journal or the
// engine would reject is an IllegalArgumentException instead: it is checked before
// anything is written, gets no sequence number, and the sequencer keeps running.
//
// Only the sequencer may call the engine's processOrder and cancel: its lock is what
// keeps a result's status and remaining consistent with its trades. The exception is
// Replay, which runs before the sequencer exists.
public class Sequencer {

    // The engine's answer to one input.
    public sealed interface Result permits OrderResult, CancelResult {
        long sequence();
    }

    // status and remaining as matching left the order, read under the lock: once it
    // rests, a later input can fill or cancel it.
    public record OrderResult(long sequence, List<Trade> trades, OrderStatus status, long remaining)
            implements Result {
    }

    public record CancelResult(long sequence, OptionalLong cancelledQuantity) implements Result {
    }

    private final JournalWriter journal;
    private final MatchingEngine engine;
    private long nextSequence;
    private boolean failed;

    // nextSequence is 1 for an empty journal, otherwise one past the last journaled record.
    public Sequencer(JournalWriter journal, MatchingEngine engine, long nextSequence) {
        this.journal = journal;
        this.engine = engine;
        this.nextSequence = nextSequence;
    }

    public synchronized OrderResult submit(Order order) throws IOException {
        requireRunning();
        engine.validate(order);
        long sequence = nextSequence;
        JournalRecord record = new JournalRecord.NewOrder(sequence, order.orderId(), order.accountId(),
                order.clientOrderId(), order.symbol(), order.side(), order.orderType(), order.price(),
                order.quantity(), order.createdAt());
        try {
            journal.append(record);
        } catch (IOException e) {
            failed = true;
            throw e;
        }
        nextSequence++;

        List<Trade> trades = engine.processOrder(order);
        return new OrderResult(sequence, trades, order.status(), order.remaining());
    }

    // The cancel is journaled even if the engine finds no resting order, since replay
    // must see every input the engine saw.
    public synchronized CancelResult cancel(String symbol, long orderId) throws IOException {
        requireRunning();
        long sequence = nextSequence;
        JournalRecord record = new JournalRecord.Cancel(sequence, symbol, orderId);
        try {
            journal.append(record);
        } catch (IOException e) {
            failed = true;
            throw e;
        }
        nextSequence++;

        OptionalLong cancelledQuantity = engine.cancel(symbol, orderId);
        return new CancelResult(sequence, cancelledQuantity);
    }

    private void requireRunning() {
        if (failed) {
            throw new IllegalStateException(
                    "Sequencer stopped after a failed journal write; restart to replay and reconcile");
        }
    }
}
