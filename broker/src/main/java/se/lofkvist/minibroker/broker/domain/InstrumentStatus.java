package se.lofkvist.minibroker.broker.domain;

// Matches the CHECK constraint on instruments.status.
public enum InstrumentStatus {
    ACTIVE,
    HALTED,
    DELISTED
}
