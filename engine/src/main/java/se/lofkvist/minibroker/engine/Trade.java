package se.lofkvist.minibroker.engine;

import java.time.Instant;

// Matches the "trades" table.
public record Trade(long tradeId,
        long buyOrderId,
        long sellOrderId,
        long buyAccountId,
        long sellAccountId,
        String symbol,
        long price,
        long quantity,
        Instant executedAt) {
}
