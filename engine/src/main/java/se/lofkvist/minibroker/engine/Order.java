package se.lofkvist.minibroker.engine;

import java.time.Instant;

// Matches the "orders" table.
public class Order {
    private final long orderId;
    private final long accountId;
    private final String clientOrderId;
    private final String symbol;
    private final Side side;
    private final OrderType orderType;
    private final long price; // in öre; NULL in the database for MARKET orders
    private final long quantity;
    private long remaining;
    private final long sequence;
    private OrderStatus status;
    private final Instant createdAt;

    public Order(long orderId, long accountId, String clientOrderId, String symbol, Side side,
            OrderType orderType, long price, long quantity, long remaining, long sequence,
            OrderStatus status, Instant createdAt) {
        this.orderId = orderId;
        this.accountId = accountId;
        this.clientOrderId = clientOrderId;
        this.symbol = symbol;
        this.side = side;
        this.orderType = orderType;
        this.price = price;
        this.quantity = quantity;
        this.remaining = remaining;
        this.sequence = sequence;
        this.status = status;
        this.createdAt = createdAt;
    }
}
