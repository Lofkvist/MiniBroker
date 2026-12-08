package se.lofkvist.minibroker.broker.domain;

// Snapshot of a "positions" row. costBasis is the total cost of the held shares in öre;
// reservedQuantity is held by open SELL orders.
public record Position(long positionId,
        long accountId,
        String symbol,
        long quantity,
        long costBasis,
        long reservedQuantity) {

    public long spendableQuantity() {
        return quantity - reservedQuantity;
    }
}
