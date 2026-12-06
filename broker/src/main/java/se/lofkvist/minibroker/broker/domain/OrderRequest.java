package se.lofkvist.minibroker.broker.domain;

import java.util.Objects;

import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

// What a customer sends to place an order: only the values the customer decides.
// The system adds the rest (order id, remaining, sequence, status, created time).
// price is in öre and null for MARKET orders, which have no price limit.
public record OrderRequest(long accountId,
        String clientOrderId,
        String symbol,
        Side side,
        OrderType orderType,
        Long price,
        long quantity) {

    // Compact constructor: rules that follow from the request's own values alone.
    // Rules that need the database (instrument, tick/lot size, account, funds) are
    // checked in Broker.placeOrder.
    public OrderRequest {
        Objects.requireNonNull(clientOrderId, "clientOrderId");
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(orderType, "orderType");

        if (clientOrderId.isBlank()) {
            throw new IllegalArgumentException("clientOrderId must not be blank");
        }
        if (symbol.isBlank()) {
            throw new IllegalArgumentException("symbol must not be blank");
        }
        if (quantity <= 0) {
            throw new IllegalArgumentException("quantity must be positive, was " + quantity);
        }
        if (orderType == OrderType.MARKET && price != null) {
            throw new IllegalArgumentException("MARKET orders must not have a price, was " + price);
        }
        if (orderType != OrderType.MARKET && price == null) {
            throw new IllegalArgumentException(orderType + " orders must have a price");
        }
        if (price != null && price <= 0) {
            throw new IllegalArgumentException("price must be positive, was " + price);
        }
    }
}
