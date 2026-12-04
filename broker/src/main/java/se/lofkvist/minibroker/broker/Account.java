package se.lofkvist.minibroker.broker;

import java.time.Instant;

// Matches the "accounts" table. A snapshot of one row as read from the database;
// balances change only through SQL, never by changing this object.
record Account(long accountId,
        AccountType accountType,
        String label,
        long cash,
        long reservedCash,
        Instant createdAt) {
}
