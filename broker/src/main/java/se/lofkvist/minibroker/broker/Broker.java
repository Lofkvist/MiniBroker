package se.lofkvist.minibroker.broker;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;

import javax.sql.DataSource;

import se.lofkvist.minibroker.broker.domain.Account;
import se.lofkvist.minibroker.broker.domain.AccountType;
import se.lofkvist.minibroker.broker.domain.Instrument;
import se.lofkvist.minibroker.broker.domain.InstrumentStatus;
import se.lofkvist.minibroker.broker.domain.OrderRequest;
import se.lofkvist.minibroker.broker.domain.OrderRow;
import se.lofkvist.minibroker.broker.domain.Position;
import se.lofkvist.minibroker.broker.repository.AccountRepository;
import se.lofkvist.minibroker.broker.repository.InstrumentRepository;
import se.lofkvist.minibroker.broker.repository.LedgerRepository;
import se.lofkvist.minibroker.broker.repository.OrderRepository;
import se.lofkvist.minibroker.broker.repository.PositionRepository;
import se.lofkvist.minibroker.engine.MatchingEngine;
import se.lofkvist.minibroker.engine.Order;
import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.Trade;

// The broker's operations: accounts, money, orders. Each public operation opens a
// connection and decides what is one database transaction; the repositories hold
// the SQL.
public class Broker {
    // Price protection for MARKET orders: a MARKET BUY may pay at most this many
    // percent above the best ask, a MARKET SELL may sell at most this many percent
    // below the best bid, both measured when the order arrives.
    private static final long MARKET_BAND_PERCENT = 5;

    private final DataSource dataSource;
    private final AccountRepository accountRepository;
    private final LedgerRepository ledgerRepository;
    private final InstrumentRepository instrumentRepository;
    private final PositionRepository positionRepository;
    private final OrderRepository orderRepository;
    private final MatchingEngine matchingEngine;

    Broker(DataSource dataSource, AccountRepository accountRepository, LedgerRepository ledgerRepository,
            InstrumentRepository instrumentRepository, PositionRepository positionRepository,
            OrderRepository orderRepository, MatchingEngine matchingEngine) {
        this.dataSource = dataSource;
        this.accountRepository = accountRepository;
        this.ledgerRepository = ledgerRepository;
        this.instrumentRepository = instrumentRepository;
        this.positionRepository = positionRepository;
        this.orderRepository = orderRepository;
        this.matchingEngine = matchingEngine;
    }

    // Opens a new account with zero cash and returns its database-generated id.
    long createAccount(AccountType type, String label) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return accountRepository.insertAccount(conn, type, label);
        }
    }

    // Books money that has arrived from the bank: moves amount from the EXTERNAL
    // account to the customer's account. externalReference is the bank's payment
    // id, so the same payment can only be credited once. Returns the ledger
    // transaction id.
    long deposit(long accountId, long amount, String externalReference) throws SQLException {
        if (amount <= 0) {
            throw new IllegalArgumentException("Deposit amount must be positive, was " + amount);
        }

        try (Connection conn = dataSource.getConnection()) {
            // Turn off auto-commit: everything below is one database transaction.
            conn.setAutoCommit(false);
            try {
                // The account must exist and be a CUSTOMER account.
                Account account = accountRepository.findById(conn, accountId)
                        .orElseThrow(() -> new IllegalArgumentException("No account with id " + accountId));
                if (account.accountType() != AccountType.CUSTOMER) {
                    throw new IllegalArgumentException(
                            "Deposits are only allowed into CUSTOMER accounts, not " + account.accountType());
                }

                long externalAccountId = accountRepository.findExternalAccountId(conn);

                // The ledger: one DEPOSIT transaction, EXTERNAL -amount, customer +amount.
                long transactionId = ledgerRepository.insertTransaction(conn, "DEPOSIT", externalReference);
                ledgerRepository.insertEntry(conn, transactionId, externalAccountId, "SEK", -amount);
                ledgerRepository.insertEntry(conn, transactionId, accountId, "SEK", amount);

                // The balances, matching the ledger entries above.
                accountRepository.adjustCash(conn, externalAccountId, -amount);
                accountRepository.adjustCash(conn, accountId, amount);

                conn.commit();
                return transactionId;
            } catch (SQLException | RuntimeException e) {
                // Any failure above: undo every statement of this transaction, then
                // pass the error on to the caller.
                conn.rollback();
                throw e;
            }
        }
    }

    // Books shares that have arrived from outside (another broker, via Euroclear):
    // moves quantity shares of symbol from the EXTERNAL account to the customer's
    // account, at a total cost basis of cost öre. externalReference is the transfer's
    // id, so the same transfer can only be booked once. Returns the ledger
    // transaction id.
    long transferSecuritiesIn(long accountId, String symbol, long quantity, long cost, String externalReference)
            throws SQLException {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Quantity less than or equal to zero.");
        }
        if (cost < 0) {
            throw new IllegalArgumentException("Cost less than zero.");
        }

        try (Connection conn = dataSource.getConnection()) {
            // Turn off auto-commit: everything below is one database transaction.
            conn.setAutoCommit(false);
            try {
                // 1. Check against the database.
                // - the account exists and is a CUSTOMER account
                Account account = accountRepository.findById(conn, accountId)
                        .orElseThrow(() -> new IllegalArgumentException("No account with id " + accountId));
                if (account.accountType() != AccountType.CUSTOMER) {
                    throw new IllegalArgumentException(
                            "Securities can only be transferred into CUSTOMER accounts, not "
                                    + account.accountType());
                }
                // - the instrument exists. Any status is fine: a transfer is not
                //   trading, so HALTED shares can still be moved in. No lot size check
                //   either: that is a trading rule, and odd quantities can be owned.
                instrumentRepository.findById(conn, symbol)
                        .orElseThrow(() -> new IllegalArgumentException("No instrument with symbol " + symbol));

                // 2. The ledger: one SECURITIES_TRANSFER_IN transaction, EXTERNAL
                //    -quantity, customer +quantity, in the symbol (not SEK).
                //    externalReference is the Euroclear transfer id; its UNIQUE
                //    constraint means the same transfer can only be booked once.
                long transactionId = ledgerRepository.insertTransaction(conn, "SECURITIES_TRANSFER_IN",
                        externalReference);
                long externalAccountId = accountRepository.findExternalAccountId(conn);
                ledgerRepository.insertEntry(conn, transactionId, externalAccountId, symbol, -quantity);
                ledgerRepository.insertEntry(conn, transactionId, accountId, symbol, quantity);

                // 3. The position, matching the ledger. cost is what the customer
                //    originally paid (from the transferring broker): it becomes part of
                //    the cost basis, needed for tax when the shares are sold.
                //    EXTERNAL gets no positions row: its share balance is only in the
                //    ledger.
                positionRepository.addShares(conn, accountId, symbol, quantity, cost);

                // 4. Commit and return the ledger transaction id.
                conn.commit();
                return transactionId;
            } catch (SQLException | RuntimeException e) {
                // Any failure above: undo every statement of this transaction, then
                // pass the error on to the caller.
                conn.rollback();
                throw e;
            }
        }
    }

    // Places an order: validates it, reserves the cash or shares it needs, stores it,
    // then matches it in the order book and books the resulting trades.
    // The request's own values were already checked by OrderRequest's compact
    // constructor. Returns the database-generated order id.
    long placeOrder(OrderRequest request) throws SQLException {
        // Declared out here because they are set inside the transaction below but used
        // after it (steps 4 and 5).
        // The stored order, from step 3: its order_id and created_at are needed later.
        OrderRow orderRow;
        // What step 2 reserved, kept for step 5 to release the unused part. Only one
        // of them is used: cash (öre) for a BUY, shares for a SELL.
        long reservedCash = 0;
        long reservedShares = 0;

        // Steps 1-3: one database transaction. When it commits, the order and its
        // reservation exist together; if anything fails, neither does.
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // 1. Validate against the database.
                // - the account exists and is a CUSTOMER account
                Account account = accountRepository.findById(conn, request.accountId())
                        .orElseThrow(() -> new IllegalArgumentException("No account with id " + request.accountId()));
                if (account.accountType() != AccountType.CUSTOMER) {
                    throw new IllegalArgumentException(
                            "Only CUSTOMER accounts can place orders, not " + account.accountType());
                }
                // - the instrument exists and is ACTIVE
                Instrument instrument = instrumentRepository.findById(conn, request.symbol())
                        .orElseThrow(
                                () -> new IllegalArgumentException("No instrument with symbol " + request.symbol()));
                if (instrument.status() != InstrumentStatus.ACTIVE) {
                    throw new IllegalArgumentException(
                            "Instrument " + request.symbol() + " is not ACTIVE, it is " + instrument.status());
                }
                // - the price is a multiple of the instrument's tick size (MARKET has no price)
                if (request.price() != null && request.price() % instrument.tickSize() != 0) {
                    throw new IllegalArgumentException("Price " + request.price() + " is not a multiple of "
                            + request.symbol() + "'s tick size " + instrument.tickSize());
                }
                // - the quantity is a multiple of the instrument's lot size
                if (request.quantity() % instrument.lotSize() != 0) {
                    throw new IllegalArgumentException("Quantity " + request.quantity() + " is not a multiple of "
                            + request.symbol() + "'s lot size " + instrument.lotSize());
                }

                // - a MARKET order becomes an IOC with a protective price limit (see
                //   marketAsIoc), so the engine never trades it at any price
                OrderRequest toPlace = request;
                if (request.orderType() == OrderType.MARKET) {
                    toPlace = marketAsIoc(request, instrument);
                }

                // 2. Reserve what the order needs. Nothing leaves the account yet: the
                //    reservation only stops the same cash or shares being used twice.
                if (request.side() == Side.BUY) {
                    // BUY reserves cash: limit price * quantity, the most it can cost.
                    // A BUY always has a price here (a MARKET order got one above).
                    // multiplyExact throws instead of silently overflowing.
                    long spendableCash = account.spendableCash();
                    long toReserve = Math.multiplyExact(toPlace.price(), toPlace.quantity());

                    if (toReserve > spendableCash) {
                        throw new IllegalArgumentException("Insufficient funds: order needs " + toReserve
                                + " öre, spendable is " + spendableCash);
                    }

                    accountRepository.adjustReservedCash(conn, request.accountId(), toReserve);
                    reservedCash = toReserve;
                } else {
                    // SELL reserves the shares being sold.
                    Position position = positionRepository
                            .findByAccountAndSymbol(conn, request.accountId(), request.symbol())
                            .orElseThrow(() -> new IllegalArgumentException(
                                    "Account " + request.accountId() + " holds no " + request.symbol()));

                    if (request.quantity() > position.spendableQuantity()) {
                        throw new IllegalArgumentException("Insufficient shares: order sells " + request.quantity()
                                + " " + request.symbol() + ", spendable is " + position.spendableQuantity());
                    }

                    positionRepository.adjustReservedQuantity(conn, request.accountId(), request.symbol(),
                            request.quantity());
                    reservedShares = request.quantity();
                }

                // 3. Store the order: status NEW, remaining = quantity, sequence NULL until
                //    the sequencer exists. A repeated clientOrderId for the same account
                //    is rejected by the UNIQUE constraint.
                //    A converted MARKET order is stored as the IOC it became.
                orderRow = orderRepository.insertOrder(conn, toPlace);

                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }

        // 4. Match in the engine.
        // The engine's live Order, built from the stored row. The engine uses plain
        // longs, so a null becomes 0: the price is never null in practice (MARKET
        // orders became IOC in step 1), and there is no sequence until the sequencer
        // exists.
        Order order = new Order(
                orderRow.orderId(),
                orderRow.accountId(),
                orderRow.clientOrderId(),
                orderRow.symbol(),
                orderRow.side(),
                orderRow.orderType(),
                orderRow.price() != null ? orderRow.price() : 0,
                orderRow.quantity(),
                orderRow.remaining(),
                orderRow.sequence() != null ? orderRow.sequence() : 0,
                orderRow.status(),
                orderRow.createdAt());

        // Matches the order in its symbol's book. Changes order (remaining, status) and
        // returns the trades it produced, which step 5 books.
        List<Trade> trades = matchingEngine.processOrder(order);

        // Its state right after matching, copied before anything else can change it:
        // if it now rests in the book, another thread's order or a cancelOrder can
        // change the live Order while step 5 runs.
        OrderStatus statusAfterMatching = order.status();
        long remainingAfterMatching = order.remaining();

        // 5. Write the engine's result back to the database. Steps 1-3 are already
        //    committed, so this is new work in its own transactions, on one new
        //    connection.
        // Known gap until the sequencer (roadmap step 4): if the program crashes
        // between step 4 and step 5, the in-memory book has changed but the database
        // has not, and the two disagree.
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);

            // 5a. Book each trade, one transaction per trade: the engine has already
            //     made them, so a failure in one must not undo the ones before it.
            for (Trade trade : trades) {
                try {
                    onTrade(conn, trade);
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
            }

            // 5b. Settle the incoming order's leftover reservation, in one more
            //     transaction. onTrade already released what each trade used. Of the
            //     rest, the order keeps only what it still needs: price * remaining
            //     (BUY) or remaining (SELL) if it is a LIMIT order resting in the book,
            //     nothing otherwise (filled, or cancelled: MARKET/IOC leftover, FOK
            //     not fillable, self-trade prevention). Everything else is released.
            //     For a BUY this also returns what a lower trade price saved.
            try {
                boolean cancelled = statusAfterMatching == OrderStatus.CANCELLED;
                boolean resting = !cancelled && order.orderType() == OrderType.LIMIT && remainingAfterMatching > 0;
                long filled = order.quantity() - remainingAfterMatching;

                if (order.side() == Side.BUY) {
                    long spent = 0;
                    for (Trade trade : trades) {
                        spent = Math.addExact(spent, Math.multiplyExact(trade.price(), trade.quantity()));
                    }
                    long stillReserved = reservedCash - spent;
                    long keep = resting ? Math.multiplyExact(order.price(), remainingAfterMatching) : 0;
                    long release = stillReserved - keep;
                    if (release > 0) {
                        accountRepository.adjustReservedCash(conn, order.accountId(), -release);
                    }
                } else {
                    long stillReserved = reservedShares - filled;
                    long keep = resting ? remainingAfterMatching : 0;
                    long release = stillReserved - keep;
                    if (release > 0) {
                        positionRepository.adjustReservedQuantity(conn, order.accountId(), order.symbol(), -release);
                    }
                }

                // fill() in onTrade stored FILLED or PARTIALLY_FILLED; a cancelled
                // order's final status comes from the engine.
                if (cancelled) {
                    orderRepository.updateRemainingAndStatus(conn, order.orderId(), remainingAfterMatching,
                            OrderStatus.CANCELLED);
                }

                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }

        return orderRow.orderId();
    }

    // Turns a MARKET order into an IOC with a protective limit, MARKET_BAND_PERCENT
    // from the best price on the other side:
    // - BUY: best ask + band, rounded down to the tick size
    // - SELL: best bid - band, rounded up to the tick size
    // Rounding towards the best price keeps the limit inside the band, and never past
    // the best price itself, which is on a tick.
    // Why: the engine matches a MARKET order at any price. An unlimited BUY could cost
    // more than the account has; an unlimited SELL could sell far below the market in
    // a thin book. The customer still trades at the best prices available; only fills
    // beyond the band are cut off, and IOC cancels that leftover.
    // Rejects the order if the other side of the book is empty: nothing to trade with.
    private OrderRequest marketAsIoc(OrderRequest request, Instrument instrument) {
        long tick = instrument.tickSize();
        long limit;

        if (request.side() == Side.BUY) {
            Long bestAsk = matchingEngine.bestAsk(request.symbol());
            if (bestAsk == null) {
                throw new IllegalArgumentException("No sell orders in " + request.symbol() + ": nothing to buy");
            }
            long band = Math.multiplyExact(bestAsk, MARKET_BAND_PERCENT) / 100;
            limit = Math.addExact(bestAsk, band);
            limit = limit - limit % tick; // round down
        } else {
            Long bestBid = matchingEngine.bestBid(request.symbol());
            if (bestBid == null) {
                throw new IllegalArgumentException("No buy orders in " + request.symbol() + ": nothing to sell to");
            }
            long band = Math.multiplyExact(bestBid, MARKET_BAND_PERCENT) / 100;
            limit = bestBid - band;
            if (limit % tick != 0) {
                limit = limit - limit % tick + tick; // round up
            }
        }

        return new OrderRequest(request.accountId(), request.clientOrderId(), request.symbol(), request.side(),
                OrderType.IOC, limit, request.quantity());
    }

    // Books one trade from the engine: the trades row, the TRADE ledger transaction,
    // both accounts' cash and positions, the reservations the trade used up, and both
    // orders' remaining and status.
    // The caller owns conn and its transaction: everything here is one trade, and
    // should commit or roll back together.
    void onTrade(Connection conn, Trade trade) throws SQLException {
        long buyer = trade.buyAccountId();
        long seller = trade.sellAccountId();
        String symbol = trade.symbol();
        long quantity = trade.quantity();
        // What the buyer pays and the seller receives, in öre.
        long tradeAmount = Math.multiplyExact(trade.price(), quantity);

        // 1. The trades row. First, because the ledger transaction references it.
        String sql = "INSERT INTO trades (trade_id, buy_order_id, sell_order_id, buy_account_id, "
                + "sell_account_id, symbol, price, quantity, executed_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, trade.tradeId());
            ps.setLong(2, trade.buyOrderId());
            ps.setLong(3, trade.sellOrderId());
            ps.setLong(4, buyer);
            ps.setLong(5, seller);
            ps.setString(6, symbol);
            ps.setLong(7, trade.price());
            ps.setLong(8, quantity);
            ps.setTimestamp(9, Timestamp.from(trade.executedAt()));

            ps.executeUpdate();
        }

        // 2. The ledger: one TRADE transaction, four entries. Each asset sums to zero:
        //    cash goes from buyer to seller, shares from seller to buyer.
        long transactionId = ledgerRepository.insertTradeTransaction(conn, trade.tradeId());
        ledgerRepository.insertEntry(conn, transactionId, buyer, "SEK", -tradeAmount);
        ledgerRepository.insertEntry(conn, transactionId, seller, "SEK", tradeAmount);
        ledgerRepository.insertEntry(conn, transactionId, seller, symbol, -quantity);
        ledgerRepository.insertEntry(conn, transactionId, buyer, symbol, quantity);

        // 3. The balances, matching the ledger entries above. Each reservation is
        //    released before the asset moves: the CHECKs (reserved <= cash,
        //    reserved <= quantity) are checked after every statement.
        // Buyer: release the cash reservation, then pay. Seller: receive the cash.
        accountRepository.adjustReservedCash(conn, buyer, -tradeAmount);
        accountRepository.adjustCash(conn, buyer, -tradeAmount);
        accountRepository.adjustCash(conn, seller, tradeAmount);

        // Seller: release the share reservation, then hand the shares to the buyer.
        positionRepository.adjustReservedQuantity(conn, seller, symbol, -quantity);
        positionRepository.removeShares(conn, seller, symbol, quantity);
        positionRepository.addShares(conn, buyer, symbol, quantity, tradeAmount);

        // 4. Both orders: remaining down by quantity, status FILLED or
        //    PARTIALLY_FILLED. One of them is the incoming order, the other the
        //    resting order it matched.
        orderRepository.fill(conn, trade.buyOrderId(), quantity);
        orderRepository.fill(conn, trade.sellOrderId(), quantity);
    }

    void cancelOrder(long accountId, long orderId) throws SQLException {
        // 1. Validity checks
        OrderRow orderRow;
        try (Connection conn = dataSource.getConnection()) {
            orderRow = orderRepository.findById(conn, orderId)
                    .orElseThrow(() -> new IllegalArgumentException("No order " + orderId));
        }
        // Another account's order gets the same message as a missing one, so nobody
        // can find out which order ids exist.
        if (orderRow.accountId() != accountId) {
            throw new IllegalArgumentException("No order " + orderId);
        }
        if (orderRow.status() != OrderStatus.NEW && orderRow.status() != OrderStatus.PARTIALLY_FILLED) {
            throw new IllegalArgumentException("Only NEW or PARTIALLY_FILLED orders can be cancelled, order "
                    + orderId + " is " + orderRow.status());
        }

        // 2. Cancel in the engine first: the engine decides, the database records it.
        // It returns what was left of the order in the engine. That is the number to
        // release: the database's remaining can still be higher, if trades the engine
        // made just before the cancel are not booked yet. Those trades release their
        // own part of the reservation in onTrade.
        // Empty: the order is not resting in the book (e.g. filled since step 1).
        long cancelledQuantity = matchingEngine.cancel(orderRow.symbol(), orderRow.orderId())
                .orElseThrow(() -> new IllegalArgumentException("Order " + orderId + " is no longer in the book"));

        // 3. Record it in the database, in one transaction: release the reservation
        //    for the cancelled quantity, and store CANCELLED. remaining is left alone:
        //    fill() brings it down as the outstanding trades are booked, and keeps
        //    the status CANCELLED.
        // Known gap until the sequencer: a crash between step 2 and step 3 leaves the
        // order cancelled in the engine but reserved and open in the database.
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                if (orderRow.side() == Side.BUY) {
                    // A resting BUY always has a price (MARKET orders became IOC and
                    // never rest).
                    accountRepository.adjustReservedCash(conn, accountId,
                            -Math.multiplyExact(orderRow.price(), cancelledQuantity));
                } else {
                    positionRepository.adjustReservedQuantity(conn, accountId, orderRow.symbol(), -cancelledQuantity);
                }

                orderRepository.updateStatus(conn, orderId, OrderStatus.CANCELLED);

                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }
    }

}
