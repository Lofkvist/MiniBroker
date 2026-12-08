package se.lofkvist.minibroker.broker.domain;

import java.time.Instant;

import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

// Snapshot of an "orders" row. price is null for MARKET orders; sequence is null
// until the sequencer assigns one.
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
