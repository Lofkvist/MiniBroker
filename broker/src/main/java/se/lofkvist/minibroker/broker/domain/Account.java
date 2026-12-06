package se.lofkvist.minibroker.broker.domain;

import java.time.Instant;

// Matches the "accounts" table. A snapshot of one row as read from the database;
// balances change only through SQL, never by changing this object.
public record Account(long accountId,
        AccountType accountType,
        String label,
        long cash,
        long reservedCash,
        Instant createdAt) {

    public long spendableCash() {
        return cash - reservedCash;
    }
}
