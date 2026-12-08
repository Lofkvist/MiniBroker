package se.lofkvist.minibroker.broker.domain;

import java.time.Instant;

// Snapshot of an "accounts" row.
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
