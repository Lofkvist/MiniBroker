package se.lofkvist.minibroker.engine;

import java.time.Instant;

// An order inside the engine. remaining and status change as it trades; everything
// else is fixed when it arrives.
public class Order {
    private final long orderId;
    private final long accountId;
    private final String clientOrderId;
    private final String symbol;
    private final Side side;
    private final OrderType orderType;
    private final long price; // in öre; ignored for MARKET orders
    private final long quantity;
    private long remaining;
    private OrderStatus status;
    private final Instant createdAt;

    public Order(long orderId, long accountId, String clientOrderId, String symbol, Side side,
            OrderType orderType, long price, long quantity, long remaining,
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
        this.status = status;
        this.createdAt = createdAt;
    }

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

    public String clientOrderId() {
        return clientOrderId;
    }

    public void cancel() {
        this.status = OrderStatus.CANCELLED;
    }

    public void fill(long filled) {
        this.remaining -= filled;
        if (this.remaining == 0) {
            this.status = OrderStatus.FILLED;
        } else {
            this.status = OrderStatus.PARTIALLY_FILLED;
        }
    }
}
