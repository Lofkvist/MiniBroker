package se.lofkvist.minibroker.benchmarks;

import java.time.Instant;

import se.lofkvist.minibroker.engine.Order;
import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

// Orders shared by the benchmarks. Buyers and sellers are different accounts, so
// self-trade prevention never stops a match.
final class BenchmarkOrders {

    static final String SYMBOL = "VOLV-B";
    static final long BUYER = 1;
    static final long SELLER = 2;
    static final long PRICE = 25_000;
    static final long QUANTITY = 100;
    // The length of a UUID, a typical client order id.
    static final String CLIENT_ORDER_ID = "3f2b8c1e-5d47-4a90-9c3e-7b1f0a6d2e58";
    // Fixed, so reading the clock is not part of any measurement.
    static final Instant CREATED_AT = Instant.parse("2026-01-02T09:00:00Z");

    private BenchmarkOrders() {
    }

    static Order order(long orderId, Side side, OrderType type, long price) {
        return new Order(orderId, side == Side.BUY ? BUYER : SELLER, CLIENT_ORDER_ID, SYMBOL, side, type,
                price, QUANTITY, QUANTITY, OrderStatus.NEW, CREATED_AT);
    }
}
