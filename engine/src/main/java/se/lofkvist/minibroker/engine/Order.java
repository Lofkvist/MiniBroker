package se.lofkvist.minibroker.engine;

public class Order {
    private final long orderId;
    private final long accountId;
    private final Side side;
    private final OrderType orderType;
    private final long price;
    private final long quantity;
    private final long seq;
    private long remaining;

    public Order(long orderId, long accountId, Side side, OrderType orderType, long price, long quantity, long seq) {
        this.orderId = orderId;
        this.accountId = accountId;
        this.side = side;
        this.orderType = orderType;
        this.price = price;
        this.quantity = quantity;
        this.seq = seq;
        this.remaining = quantity;
    }
}
