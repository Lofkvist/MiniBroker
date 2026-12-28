package se.lofkvist.minibroker.broker.domain;

import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

// A customer's order as submitted. price is in öre and null for MARKET orders.
public record OrderRequest(long accountId,
        String clientOrderId,
        String symbol,
        Side side,
        OrderType orderType,
        Long price,
        long quantity) {

    // Limits that keep price x quantity, plus the MARKET band, far inside a long, so no
    // reservation or trade amount can overflow. MAX_PRICE is 10 million SEK a share.
    public static final long MAX_PRICE = 1_000_000_000L;
    public static final long MAX_QUANTITY = 1_000_000_000L;
    public static final int MAX_CLIENT_ORDER_ID_LENGTH = 64;

    // Checks that need the database are done in Broker.placeOrder.
    public OrderRequest {
        // IllegalArgumentException, not NullPointerException: a missing field is the caller's mistake.
        if (clientOrderId == null) {
            throw new IllegalArgumentException("Client order id must not be null");
        }
        if (symbol == null) {
            throw new IllegalArgumentException("Symbol must not be null");
        }
        if (side == null) {
            throw new IllegalArgumentException("Side must not be null");
        }
        if (orderType == null) {
            throw new IllegalArgumentException("Order type must not be null");
        }

        if (clientOrderId.isBlank()) {
            throw new IllegalArgumentException("Client order id must not be blank");
        }
        if (clientOrderId.length() > MAX_CLIENT_ORDER_ID_LENGTH) {
            throw new IllegalArgumentException("Client order id must be at most " + MAX_CLIENT_ORDER_ID_LENGTH
                    + " characters, was " + clientOrderId.length());
        }
        if (symbol.isBlank()) {
            throw new IllegalArgumentException("Symbol must not be blank");
        }
        if (quantity <= 0) {
            throw new IllegalArgumentException("Quantity must be positive, was " + quantity);
        }
        if (quantity > MAX_QUANTITY) {
            throw new IllegalArgumentException("Quantity must be at most " + MAX_QUANTITY + ", was " + quantity);
        }
        if (orderType == OrderType.MARKET && price != null) {
            throw new IllegalArgumentException("MARKET orders must not have a price, was " + price);
        }
        if (orderType != OrderType.MARKET && price == null) {
            throw new IllegalArgumentException(orderType + " orders must have a price");
        }
        if (price != null && price <= 0) {
            throw new IllegalArgumentException("Price must be positive, was " + price);
        }
        if (price != null && price > MAX_PRICE) {
            throw new IllegalArgumentException("Price must be at most " + MAX_PRICE + " öre, was " + price);
        }
    }
}
