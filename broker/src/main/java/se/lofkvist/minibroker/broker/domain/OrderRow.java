package se.lofkvist.minibroker.broker.domain;

import java.time.Instant;

import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

// Matches the "orders" table. A snapshot of one row as read from the database.
// The live, mutable order that matching works on is the engine's Order; this is
// what is stored. price is null for MARKET orders; sequence is null until the
// sequencer assigns one.
public record OrderRow(long orderId,
        long accountId,
        String clientOrderId,
        String symbol,
        Side side,
        OrderType orderType,
        Long price,
        long quantity,
        long remaining,
        Long sequence,
        OrderStatus status,
        Instant createdAt) {
}
