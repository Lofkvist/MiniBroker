package se.lofkvist.minibroker.broker;

import java.util.HashMap;
import java.util.Map;

import se.lofkvist.minibroker.engine.Order;

class Account {
    private final long accountId;
    private long cash;
    private long reservedCash;
    private final Map<Long, Order> openOrders = new HashMap<>();
    private final Map<String, Long> positions = new HashMap<>(); // symbol -> number of shares owned

    Account(long accountId, long cash) {
        this.accountId = accountId;
        this.cash = cash;
        this.reservedCash = 0;
    }
}
