package se.lofkvist.minibroker.broker;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import se.lofkvist.minibroker.engine.Order;

// Matches the "accounts" table.
class Account {
    private final long accountId;
    private final AccountType accountType;
    private long cash;
    private long reservedCash;
    private final Instant createdAt;

    // Not columns of "accounts": these live in their own tables (orders, positions).
    private final Map<Long, Order> openOrders = new HashMap<>();
    private final Map<String, Long> positions = new HashMap<>(); // symbol -> number of shares owned

    Account(long accountId, AccountType accountType, long cash, long reservedCash, Instant createdAt) {
        this.accountId = accountId;
        this.accountType = accountType;
        this.cash = cash;
        this.reservedCash = reservedCash;
        this.createdAt = createdAt;
    }
}
