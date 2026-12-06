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

    // Getters
    public long orderId() {
        return orderId;
    }

    public OrderStatus status() {
        return status;
    }

    public long accountId() {
        return accountId;
    }

    public String symbol() {
        return symbol;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Side side() {
        return side;
    }

    public OrderType orderType() {
        return orderType;
    }

    public long price() {
        return price;
    }

    public long quantity() {
        return quantity;
    }

    public long remaining() {
        return remaining;
    }

    // Setters
    public void cancel() {
        this.status = OrderStatus.CANCELLED;
    }

    // Reduce what's left after a trade of qty shares.
    public void fill(long qty) {
        this.remaining -= qty;
        if (this.remaining == 0) {
            this.status = OrderStatus.FILLED;
        } else {
            this.status = OrderStatus.PARTIALLY_FILLED;
        }
    }
}
