package se.lofkvist.minibroker.engine.journal;

import java.time.Instant;

import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

// One engine input as stored in the journal. Replaying the records in sequence order
// reproduces the same trades, so everything the engine reads must be in the record.
public sealed interface JournalRecord permits JournalRecord.NewOrder, JournalRecord.Cancel {

    // Global order of events, starting at 1 with no gaps.
    long sequence();

    // An accepted order, after the broker's checks and the MARKET-to-IOC conversion.
    // createdAt is stored because the engine uses it as the trades' executedAt.
    record NewOrder(long sequence, long orderId, long accountId, String clientOrderId, String symbol,
            Side side, OrderType orderType, long price, long quantity, Instant createdAt)
            implements JournalRecord {
    }

    // Ownership and status are checked by the broker before the cancel is journaled.
    record Cancel(long sequence, String symbol, long orderId) implements JournalRecord {
    }
}
