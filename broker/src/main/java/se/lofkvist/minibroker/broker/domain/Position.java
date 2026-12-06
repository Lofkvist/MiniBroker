package se.lofkvist.minibroker.broker.domain;

// Matches the "positions" table. A snapshot of one row as read from the database:
// how many shares of one symbol an account holds, how many of them are reserved by
// open SELL orders, and what the held shares cost in total (öre).
public record Position(long positionId,
        long accountId,
        String symbol,
        long quantity,
        long costBasis,
        long reservedQuantity) {

    // Shares not tied up by open SELL orders: what can still be sold.
    public long spendableQuantity() {
        return quantity - reservedQuantity;
    }
}
