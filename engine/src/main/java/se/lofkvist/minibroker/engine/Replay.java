package se.lofkvist.minibroker.engine;

import java.util.ArrayList;
import java.util.List;

import se.lofkvist.minibroker.engine.journal.JournalRecord;

// Rebuilds the engine from the journal at startup. Records go to the engine directly,
// not through the Sequencer, so nothing is journaled twice. Must run before the
// Sequencer is created, while nothing else can reach the engine.
public final class Replay {

    private Replay() {
    }

    // engine must be new, with firstTradeId 1, so the replayed trades get the same ids
    // as the originals. Returns one result per record, in sequence order, equal to what
    // the Sequencer returned when the record was first processed.
    public static List<Sequencer.Result> run(List<JournalRecord> records, MatchingEngine engine) {
        List<Sequencer.Result> results = new ArrayList<>(records.size());

        for (JournalRecord record : records) {
            Sequencer.Result result = switch (record) {
                case JournalRecord.NewOrder o -> {
                    Order order = new Order(o.orderId(), o.accountId(), o.clientOrderId(), o.symbol(), o.side(),
                            o.orderType(), o.price(), o.quantity(), o.quantity(), OrderStatus.NEW, o.createdAt());
                    List<Trade> trades = engine.processOrder(order);
                    yield new Sequencer.OrderResult(o.sequence(), trades, order.status(), order.remaining());
                }
                case JournalRecord.Cancel c ->
                    new Sequencer.CancelResult(c.sequence(), engine.cancel(c.symbol(), c.orderId()));
            };
            results.add(result);
        }

        return results;
    }
}
