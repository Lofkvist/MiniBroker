package se.lofkvist.minibroker.broker.domain;

import java.util.Objects;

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

    // Checks that need the database are done in Broker.placeOrder.
    public OrderRequest {
        Objects.requireNonNull(clientOrderId, "Client order id must not be null");
        Objects.requireNonNull(symbol, "Symbol must not be null");
        Objects.requireNonNull(side, "Side must not be null");
        Objects.requireNonNull(orderType, "Order type must not be null");

        if (clientOrderId.isBlank()) {
            throw new IllegalArgumentException("Client order id must not be blank");
        }
        if (symbol.isBlank()) {
            throw new IllegalArgumentException("Symbol must not be blank");
        }
        if (quantity <= 0) {
            throw new IllegalArgumentException("Quantity must be positive, was " + quantity);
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
    }
}
