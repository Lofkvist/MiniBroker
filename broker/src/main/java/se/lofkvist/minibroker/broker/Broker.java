package se.lofkvist.minibroker.broker;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import se.lofkvist.minibroker.broker.domain.Account;
import se.lofkvist.minibroker.broker.domain.AccountType;
import se.lofkvist.minibroker.broker.domain.AccountView;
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
import se.lofkvist.minibroker.broker.repository.TradeRepository;
import se.lofkvist.minibroker.engine.MatchingEngine;
import se.lofkvist.minibroker.engine.Order;
import se.lofkvist.minibroker.engine.OrderBook.BookSnapshot;
import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Sequencer;
import se.lofkvist.minibroker.engine.Sequencer.OrderResult;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.Trade;

// Broker operations. Each operation owns its connection and transaction boundaries;
// the repositories hold the SQL.
public class Broker {
    // Maximum distance from the best opposite price at which a MARKET order may trade.
    private static final long MARKET_BAND_PERCENT = 5;

    // Symbols go into URLs and the journal, so they are short and URL-safe.
    private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9][A-Z0-9.-]*");
    private static final int MAX_SYMBOL_LENGTH = 32;

    // Per-request limits, in öre and shares. Every deposit is also taken from the shared
    // EXTERNAL account, so without a limit one huge deposit could push that account to
    // where the next customer's deposit overflows.
    private static final long MAX_DEPOSIT = 10_000_000_000L;
    private static final long MAX_TRANSFER_QUANTITY = OrderRequest.MAX_QUANTITY;
    private static final long MAX_TRANSFER_COST = 1_000_000_000_000_000L;

    private final DataSource dataSource;
    private final AccountRepository accountRepository;
    private final LedgerRepository ledgerRepository;
    private final InstrumentRepository instrumentRepository;
    private final PositionRepository positionRepository;
    private final OrderRepository orderRepository;
    private final TradeRepository tradeRepository;
    private final MatchingEngine matchingEngine;
    private final Sequencer sequencer;

    Broker(DataSource dataSource, AccountRepository accountRepository, LedgerRepository ledgerRepository,
            InstrumentRepository instrumentRepository, PositionRepository positionRepository,
            OrderRepository orderRepository, TradeRepository tradeRepository, MatchingEngine matchingEngine,
            Sequencer sequencer) {
        this.dataSource = dataSource;
        this.accountRepository = accountRepository;
        this.ledgerRepository = ledgerRepository;
        this.instrumentRepository = instrumentRepository;
        this.positionRepository = positionRepository;
        this.orderRepository = orderRepository;
        this.tradeRepository = tradeRepository;
        this.matchingEngine = matchingEngine;
        this.sequencer = sequencer;
    }

    // New instruments start out ACTIVE. tickSize is in öre, lotSize in shares. A
    // duplicate symbol is rejected by the primary key.
    public void createInstrument(String symbol, String name, long tickSize, long lotSize) throws SQLException {
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("Symbol must not be blank");
        }
        if (symbol.length() > MAX_SYMBOL_LENGTH) {
            throw new IllegalArgumentException("Symbol must be at most " + MAX_SYMBOL_LENGTH
                    + " characters, was " + symbol.length());
        }
        if (!SYMBOL.matcher(symbol).matches()) {
            throw new IllegalArgumentException(
                    "Symbol must be A-Z, 0-9, '.' and '-', starting with A-Z or 0-9, was " + symbol);
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Name must not be blank");
        }
        if (tickSize <= 0) {
            throw new IllegalArgumentException("Tick size must be positive, was " + tickSize);
        }
        if (lotSize <= 0) {
            throw new IllegalArgumentException("Lot size must be positive, was " + lotSize);
        }

        try (Connection conn = dataSource.getConnection()) {
            instrumentRepository.insertInstrument(conn, symbol, name, tickSize, lotSize);
        }
    }

    // Opening an account at a customer's request; the account belongs to that user.
    // EXTERNAL and BROKER accounts belong to the operator, who creates them with
    // createAccount.
    public long openCustomerAccount(long ownerUserId, AccountType type, String label) throws SQLException {
        if (type == null) {
            throw new IllegalArgumentException("Account type must not be null");
        }
        if (type != AccountType.CUSTOMER) {
            throw new IllegalArgumentException("Only CUSTOMER accounts can be opened, not " + type);
        }
        try (Connection conn = dataSource.getConnection()) {
            return accountRepository.insertAccount(conn, type, label, ownerUserId);
        }
    }

    // An account with no owner: no client can reach it over HTTP.
    public long createAccount(AccountType type, String label) throws SQLException {
        if (type == null) {
            throw new IllegalArgumentException("Account type must not be null");
        }

        try (Connection conn = dataSource.getConnection()) {
            return accountRepository.insertAccount(conn, type, label, null);
        }
    }

    // Credits a bank payment from EXTERNAL to the customer. externalReference is the
    // bank's payment id and can only be booked once. Returns the ledger transaction id.
    public long deposit(long accountId, long amount, String externalReference) throws SQLException {
        if (amount <= 0) {
            throw new IllegalArgumentException("Deposit amount must be positive, was " + amount);
        }
        if (amount > MAX_DEPOSIT) {
            throw new IllegalArgumentException("Deposit amount must be at most " + MAX_DEPOSIT
                    + " öre, was " + amount);
        }

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                Account account = accountRepository.findById(conn, accountId)
                        .orElseThrow(() -> new IllegalArgumentException("No account with id " + accountId));
                if (account.accountType() != AccountType.CUSTOMER) {
                    throw new IllegalArgumentException(
                            "Deposits can only be made into CUSTOMER accounts, not " + account.accountType());
                }

                long externalAccountId = accountRepository.findExternalAccountId(conn);

                long transactionId = ledgerRepository.insertTransaction(conn, "DEPOSIT", externalReference);
                ledgerRepository.insertEntry(conn, transactionId, externalAccountId, "SEK", -amount);
                ledgerRepository.insertEntry(conn, transactionId, accountId, "SEK", amount);
                accountRepository.adjustCash(conn, externalAccountId, -amount);
                accountRepository.adjustCash(conn, accountId, amount);

                conn.commit();
                return transactionId;
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }
    }

    // Validates, reserves and stores the order, matches it, then books the trades.
    // Returns the order id.
    public long placeOrder(OrderRequest request) throws SQLException, IOException {
        OrderRow orderRow;

        // Validate, reserve and store in one transaction, so an order never exists
        // without its reservation.
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                Account account = accountRepository.findById(conn, request.accountId())
                        .orElseThrow(() -> new IllegalArgumentException("No account with id " + request.accountId()));
                if (account.accountType() != AccountType.CUSTOMER) {
                    throw new IllegalArgumentException(
                            "Only CUSTOMER accounts can place orders, not " + account.accountType());
                }
                Instrument instrument = instrumentRepository.findById(conn, request.symbol())
                        .orElseThrow(
                                () -> new IllegalArgumentException("No instrument with symbol " + request.symbol()));
                if (instrument.status() != InstrumentStatus.ACTIVE) {
                    throw new IllegalArgumentException("Only ACTIVE instruments can be traded, "
                            + request.symbol() + " is " + instrument.status());
                }
                if (request.price() != null && request.price() % instrument.tickSize() != 0) {
                    throw new IllegalArgumentException("Price " + request.price() + " is not a multiple of "
                            + request.symbol() + "'s tick size " + instrument.tickSize());
                }
                if (request.quantity() % instrument.lotSize() != 0) {
                    throw new IllegalArgumentException("Quantity " + request.quantity() + " is not a multiple of "
                            + request.symbol() + "'s lot size " + instrument.lotSize());
                }

                OrderRequest toPlace = request;
                if (request.orderType() == OrderType.MARKET) {
                    toPlace = marketAsIoc(request, instrument);
                }

                if (request.side() == Side.BUY) {
                    // toPlace always has a price here: MARKET was converted above.
                    long spendableCash = account.spendableCash();
                    long toReserve = Math.multiplyExact(toPlace.price(), toPlace.quantity());

                    if (toReserve > spendableCash) {
                        throw new IllegalArgumentException("Insufficient funds: order needs " + toReserve
                                + " öre, spendable is " + spendableCash + " öre");
                    }

                    accountRepository.adjustReservedCash(conn, request.accountId(), toReserve);
                } else {
                    Position position = positionRepository
                            .findByAccountIdAndSymbol(conn, request.accountId(), request.symbol())
                            .orElseThrow(() -> new IllegalArgumentException(
                                    "Account " + request.accountId() + " holds no " + request.symbol()));

                    if (request.quantity() > position.spendableQuantity()) {
                        throw new IllegalArgumentException("Insufficient shares: order sells " + request.quantity()
                                + " " + request.symbol() + ", spendable is " + position.spendableQuantity());
                    }

                    positionRepository.adjustReservedQuantity(conn, request.accountId(), request.symbol(),
                            request.quantity());
                }

                // A duplicate clientOrderId is rejected by a UNIQUE constraint.
                orderRow = orderRepository.insertOrder(conn, toPlace);

                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }

        // price is never null here: MARKET was converted to IOC.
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
                orderRow.status(),
                orderRow.createdAt());

        // If the journal append fails, the order is left as stored, with sequence NULL:
        // whether it reached the journal is only known at restart, where reconcile
        // settles it.
        OrderResult orderResult = sequencer.submit(order);

        // A crash from here on leaves the database behind the engine; reconcile at
        // startup books what is missing.
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);

            // One transaction per trade: the engine has already made them, so a failure
            // must not undo the ones before it.
            for (Trade trade : orderResult.trades()) {
                try {
                    onTrade(conn, trade);
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
            }

            try {
                finishOrder(conn, orderRow, orderResult);
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }

        return orderRow.orderId();
    }

    // Last booking step of a placed order, after its trades: releases the reservation
    // the order no longer needs, stores a cancelled leftover, and stores the sequence.
    // The sequence is stored last, so a stored sequence means the order is fully booked.
    // onTrade released what each trade used; a resting LIMIT order keeps enough for its
    // remainder. Uses only the fields of orderRow fixed at placement. The caller owns
    // the transaction.
    void finishOrder(Connection conn, OrderRow orderRow, OrderResult result) throws SQLException {
        boolean cancelled = result.status() == OrderStatus.CANCELLED;
        boolean resting = !cancelled && orderRow.orderType() == OrderType.LIMIT && result.remaining() > 0;
        long filled = orderRow.quantity() - result.remaining();

        if (orderRow.side() == Side.BUY) {
            // Stored orders always have a price: MARKET was stored as IOC.
            long price = orderRow.price();
            long reserved = Math.multiplyExact(price, orderRow.quantity());
            long spent = 0;
            for (Trade trade : result.trades()) {
                spent = Math.addExact(spent, Math.multiplyExact(trade.price(), trade.quantity()));
            }
            long stillReserved = reserved - spent;
            long keep = resting ? Math.multiplyExact(price, result.remaining()) : 0;
            long release = stillReserved - keep;
            if (release > 0) {
                accountRepository.adjustReservedCash(conn, orderRow.accountId(), -release);
            }
        } else {
            long stillReserved = orderRow.quantity() - filled;
            long keep = resting ? result.remaining() : 0;
            long release = stillReserved - keep;
            if (release > 0) {
                positionRepository.adjustReservedQuantity(conn, orderRow.accountId(), orderRow.symbol(), -release);
            }
        }

        // onTrade stored fills; a cancel comes only from the engine.
        if (cancelled) {
            orderRepository.updateRemainingAndStatus(conn, orderRow.orderId(), result.remaining(),
                    OrderStatus.CANCELLED);
        }

        orderRepository.updateSequence(conn, orderRow.orderId(), result.sequence());
    }

    // Converts a MARKET order into an IOC limited to MARKET_BAND_PERCENT from the best
    // opposite price, rounded towards that price onto the tick grid. This bounds the
    // cash a BUY reserves and protects a SELL in a thin book.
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
            limit = limit - limit % tick;
        } else {
            Long bestBid = matchingEngine.bestBid(request.symbol());
            if (bestBid == null) {
                throw new IllegalArgumentException("No buy orders in " + request.symbol() + ": nothing to sell to");
            }
            long band = Math.multiplyExact(bestBid, MARKET_BAND_PERCENT) / 100;
            limit = bestBid - band;
            if (limit % tick != 0) {
                limit = limit - limit % tick + tick;
            }
        }

        return new OrderRequest(request.accountId(), request.clientOrderId(), request.symbol(), request.side(),
                OrderType.IOC, limit, request.quantity());
    }

    // Books one trade: trades row, ledger, balances, reservations and both orders.
    // The caller owns the transaction.
    void onTrade(Connection conn, Trade trade) throws SQLException {
        long buyer = trade.buyAccountId();
        long seller = trade.sellAccountId();
        String symbol = trade.symbol();
        long quantity = trade.quantity();
        long tradeAmount = Math.multiplyExact(trade.price(), quantity);

        accountRepository.lockAccounts(conn, buyer, seller);
        tradeRepository.insertTrade(conn, trade);

        long transactionId = ledgerRepository.insertTradeTransaction(conn, trade.tradeId());
        ledgerRepository.insertEntry(conn, transactionId, buyer, "SEK", -tradeAmount);
        ledgerRepository.insertEntry(conn, transactionId, seller, "SEK", tradeAmount);
        ledgerRepository.insertEntry(conn, transactionId, seller, symbol, -quantity);
        ledgerRepository.insertEntry(conn, transactionId, buyer, symbol, quantity);

        // Reservations are released before the asset moves, because the
        // reserved <= balance CHECKs run after every statement.
        accountRepository.adjustReservedCash(conn, buyer, -tradeAmount);
        accountRepository.adjustCash(conn, buyer, -tradeAmount);
        accountRepository.adjustCash(conn, seller, tradeAmount);

        positionRepository.adjustReservedQuantity(conn, seller, symbol, -quantity);
        positionRepository.removeShares(conn, seller, symbol, quantity);
        positionRepository.addShares(conn, buyer, symbol, quantity, tradeAmount);

        orderRepository.fill(conn, trade.buyOrderId(), quantity);
        orderRepository.fill(conn, trade.sellOrderId(), quantity);
    }

    public void cancelOrder(long accountId, long orderId) throws SQLException, IOException {
        OrderRow orderRow;
        try (Connection conn = dataSource.getConnection()) {
            orderRow = orderRepository.findById(conn, orderId)
                    .orElseThrow(() -> new IllegalArgumentException("No order with id " + orderId));
        }
        // Same message as a missing order, so order ids of other accounts are not revealed.
        if (orderRow.accountId() != accountId) {
            throw new IllegalArgumentException("No order with id " + orderId);
        }
        if (orderRow.status() != OrderStatus.NEW && orderRow.status() != OrderStatus.PARTIALLY_FILLED) {
            throw new IllegalArgumentException("Only NEW or PARTIALLY_FILLED orders can be cancelled, order "
                    + orderId + " is " + orderRow.status());
        }

        // The engine decides. Its remaining quantity is what to release: trades made
        // just before the cancel release their own part in onTrade.
        long cancelledQuantity = sequencer.cancel(orderRow.symbol(), orderRow.orderId()).cancelledQuantity()
                .orElseThrow(() -> new IllegalArgumentException("Order " + orderId + " is no longer in the book"));

        // A crash here leaves the order open in the database; reconcile at startup
        // applies the cancel.
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                applyCancel(conn, orderRow, cancelledQuantity);
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }
    }

    // Releases what a cancel freed and marks the order CANCELLED, together, so a
    // CANCELLED order has had its cancel booked. cancelledQuantity is the engine's
    // remaining at the cancel; remaining is left to fill() for trades still being
    // booked. The caller owns the transaction.
    void applyCancel(Connection conn, OrderRow orderRow, long cancelledQuantity) throws SQLException {
        if (orderRow.side() == Side.BUY) {
            accountRepository.adjustReservedCash(conn, orderRow.accountId(),
                    -Math.multiplyExact(orderRow.price(), cancelledQuantity));
        } else {
            positionRepository.adjustReservedQuantity(conn, orderRow.accountId(), orderRow.symbol(),
                    -cancelledQuantity);
        }

        orderRepository.updateStatus(conn, orderRow.orderId(), OrderStatus.CANCELLED);
    }

    // One snapshot, so cash and positions never show half of a trade.
    public AccountView getAccount(long accountId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            conn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            conn.setAutoCommit(false);
            try {
                Account account = accountRepository.findById(conn, accountId)
                        .orElseThrow(() -> new IllegalArgumentException("No account with id " + accountId));
                List<Position> positions = positionRepository.findByAccountId(conn, accountId);
                conn.commit();
                return new AccountView(account, positions);
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }
    }

    public List<OrderRow> getOrders(long accountId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            accountRepository.findById(conn, accountId)
                    .orElseThrow(() -> new IllegalArgumentException("No account with id " + accountId));
            return orderRepository.findByAccountId(conn, accountId);
        }
    }

    public OrderRow getOrder(long accountId, long orderId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            OrderRow orderRow = orderRepository.findById(conn, orderId)
                    .orElseThrow(() -> new IllegalArgumentException("No order with id " + orderId));
            // Same message as a missing order, so order ids of other accounts are not revealed.
            if (orderRow.accountId() != accountId) {
                throw new IllegalArgumentException("No order with id " + orderId);
            }
            return orderRow;
        }
    }

    public Instrument getInstrument(String symbol) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return instrumentRepository.findById(conn, symbol)
                    .orElseThrow(() -> new IllegalArgumentException("No instrument with symbol " + symbol));
        }
    }

    public BookSnapshot getBook(String symbol) throws SQLException {
        // The engine cannot tell an unknown symbol from an empty book.
        getInstrument(symbol);
        return matchingEngine.snapshot(symbol);
    }

    // Pays cash from the customer back to their bank, through EXTERNAL. Only spendable
    // cash can leave: what open BUY orders reserved stays. externalReference is the
    // bank's payment id and can only be booked once. Returns the ledger transaction id.
    public long withdraw(long accountId, long amount, String externalReference) throws SQLException {
        if (amount <= 0) {
            throw new IllegalArgumentException("Withdrawal amount must be positive, was " + amount);
        }

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                long externalAccountId = accountRepository.findExternalAccountId(conn);
                accountRepository.lockAccounts(conn, accountId, externalAccountId);

                Account account = accountRepository.findById(conn, accountId)
                        .orElseThrow(() -> new IllegalArgumentException("No account with id " + accountId));

                if (account.accountType() != AccountType.CUSTOMER) {
                    throw new IllegalArgumentException(
                            "Withdrawals can only be made from CUSTOMER accounts, not " + account.accountType());
                }

                if (account.spendableCash() < amount) {
                    throw new IllegalArgumentException("Insufficient funds: withdrawal needs " + amount
                            + " öre, spendable is " + account.spendableCash() + " öre");
                }

                long transactionId = ledgerRepository.insertTransaction(conn, "WITHDRAWAL", externalReference);
                ledgerRepository.insertEntry(conn, transactionId, accountId, "SEK", -amount);
                ledgerRepository.insertEntry(conn, transactionId, externalAccountId, "SEK", amount);

                accountRepository.adjustCash(conn, accountId, -amount);
                accountRepository.adjustCash(conn, externalAccountId, amount);

                conn.commit();
                return transactionId;
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }
    }

    // Books shares arriving via Euroclear from EXTERNAL to the customer. cost is the
    // total cost basis in öre, carried over for tax. externalReference is the transfer
    // id and can only be booked once. Returns the ledger transaction id.
    public long transferSecuritiesIn(long accountId, String symbol, long quantity, long cost,
            String externalReference) throws SQLException {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Quantity must be positive, was " + quantity);
        }
        if (quantity > MAX_TRANSFER_QUANTITY) {
            throw new IllegalArgumentException("Quantity must be at most " + MAX_TRANSFER_QUANTITY
                    + ", was " + quantity);
        }
        if (cost < 0) {
            throw new IllegalArgumentException("Cost must not be negative, was " + cost);
        }
        if (cost > MAX_TRANSFER_COST) {
            throw new IllegalArgumentException("Cost must be at most " + MAX_TRANSFER_COST + " öre, was " + cost);
        }

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                Account account = accountRepository.findById(conn, accountId)
                        .orElseThrow(() -> new IllegalArgumentException("No account with id " + accountId));
                if (account.accountType() != AccountType.CUSTOMER) {
                    throw new IllegalArgumentException(
                            "Securities can only be transferred into CUSTOMER accounts, not "
                                    + account.accountType());
                }
                // Status and lot size are trading rules and do not apply to transfers.
                instrumentRepository.findById(conn, symbol)
                        .orElseThrow(() -> new IllegalArgumentException("No instrument with symbol " + symbol));

                long transactionId = ledgerRepository.insertTransaction(conn, "SECURITIES_TRANSFER_IN",
                        externalReference);
                long externalAccountId = accountRepository.findExternalAccountId(conn);
                ledgerRepository.insertEntry(conn, transactionId, externalAccountId, symbol, -quantity);
                ledgerRepository.insertEntry(conn, transactionId, accountId, symbol, quantity);
                positionRepository.addShares(conn, accountId, symbol, quantity, cost);

                conn.commit();
                return transactionId;
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }
    }

    // Moves shares from the customer to another broker via Euroclear, through EXTERNAL. Only
    // spendable shares can leave: what open SELL orders reserved stays. The cost basis goes
    // down by the average cost, as in a sale. externalReference is the transfer id and can
    // only be booked once. Returns the ledger transaction id.
    public long transferSecuritiesOut(long accountId, String symbol, long quantity, String externalReference)
            throws SQLException {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Quantity must be positive, was " + quantity);
        }
        if (quantity > MAX_TRANSFER_QUANTITY) {
            throw new IllegalArgumentException("Quantity must be at most " + MAX_TRANSFER_QUANTITY
                    + ", was " + quantity);
        }

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // An account's type never changes, so this read needs no lock.
                Account account = accountRepository.findById(conn, accountId)
                        .orElseThrow(() -> new IllegalArgumentException("No account with id " + accountId));
                if (account.accountType() != AccountType.CUSTOMER) {
                    throw new IllegalArgumentException(
                            "Securities can only be transferred out of CUSTOMER accounts, not "
                                    + account.accountType());
                }

                Position position = positionRepository.lockByAccountIdAndSymbol(conn, accountId, symbol)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "Account " + accountId + " holds no " + symbol));

                if (quantity > position.spendableQuantity()) {
                    throw new IllegalArgumentException("Insufficient shares: transfer needs " + quantity + " " + symbol
                            + ", spendable is " + position.spendableQuantity());
                }

                long externalAccountId = accountRepository.findExternalAccountId(conn);

                long transactionId = ledgerRepository.insertTransaction(conn, "SECURITIES_TRANSFER_OUT",
                        externalReference);
                ledgerRepository.insertEntry(conn, transactionId, accountId, symbol, -quantity);
                ledgerRepository.insertEntry(conn, transactionId, externalAccountId, symbol, quantity);
                positionRepository.removeShares(conn, accountId, symbol, quantity);

                conn.commit();
                return transactionId;
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }
    }
}
