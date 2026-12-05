package se.lofkvist.minibroker.broker;

// Matches the CHECK constraint on instruments.status.
enum InstrumentStatus {
    ACTIVE, // open for trading
    HALTED, // trading temporarily suspended
    DELISTED // no longer listed
}
