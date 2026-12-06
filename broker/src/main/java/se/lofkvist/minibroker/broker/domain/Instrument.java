package se.lofkvist.minibroker.broker.domain;

// Matches the "instruments" table. A snapshot of one row as read from the database.
// tickSize is the smallest price step in öre; lotSize the smallest quantity step in shares.
public record Instrument(String symbol,
        String name,
        long tickSize,
        long lotSize,
        InstrumentStatus status) {
}
