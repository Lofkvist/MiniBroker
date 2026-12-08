package se.lofkvist.minibroker.broker.domain;

// Snapshot of an "instruments" row. tickSize is in öre, lotSize in shares.
public record Instrument(String symbol,
        String name,
        long tickSize,
        long lotSize,
        InstrumentStatus status) {
}
