package se.lofkvist.minibroker.broker.domain;

// Matches the CHECK constraint on instruments.status.
public enum InstrumentStatus {
    ACTIVE, // open for trading
    HALTED, // trading temporarily suspended
    DELISTED // no longer listed
}
