package se.lofkvist.minibroker.broker;

import java.sql.Connection;
import java.sql.SQLException;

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
import se.lofkvist.minibroker.engine.Order;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

// The broker's operations: accounts, money, orders. Each public operation opens a
// connection and decides what is one database transaction; the repositories hold
// the SQL.
public class Broker {
    private final DataSource dataSource;
    private final AccountRepository accountRepository;
    private final LedgerRepository ledgerRepository;
    private final InstrumentRepository instrumentRepository;
    private final PositionRepository positionRepository;
    private final OrderRepository orderRepository;

    Broker(DataSource dataSource, AccountRepository accountRepository, LedgerRepository ledgerRepository,
            InstrumentRepository instrumentRepository, PositionRepository positionRepository,
            OrderRepository orderRepository) {
        this.dataSource = dataSource;
        this.accountRepository = accountRepository;
        this.ledgerRepository = ledgerRepository;
        this.instrumentRepository = instrumentRepository;
        this.positionRepository = positionRepository;
        this.orderRepository = orderRepository;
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

                // 2. Reserve what the order needs. Nothing leaves the account yet: the
                //    reservation only stops the same cash or shares being used twice.
                if (request.side() == Side.BUY) {
                    // BUY reserves cash: price * quantity, or for a MARKET BUY (no price)
                    // all spendable cash; the unused part is released in step 5.
                    long spendableCash = account.spendableCash();

                    long toReserve;
                    if (request.orderType() == OrderType.MARKET) {
                        toReserve = spendableCash;
                    } else {
                        // multiplyExact throws instead of silently overflowing.
                        toReserve = Math.multiplyExact(request.price(), request.quantity());
                    }

                    if (toReserve > spendableCash) {
                        throw new IllegalArgumentException("Insufficient funds: order needs " + toReserve
                                + " öre, spendable is " + spendableCash);
                    }
                    if (toReserve == 0) { // only possible for a MARKET BUY
                        throw new IllegalArgumentException("Insufficient funds: nothing spendable");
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
                orderRow = orderRepository.insertOrder(conn, request);

                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }

        // TODO 4: match in the engine
        // The engine's live Order, built from the stored row. The engine uses plain
        // longs: a MARKET order has no price (the engine never reads it for MARKET),
        // and there is no sequence until the sequencer exists, so both become 0.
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

        // - find the OrderBook for request.symbol() (Open: Broker holds a
        //   Map<String, OrderBook>; trade ids from separate books collide)
        // - List<Trade> trades = orderBook.processOrder(order)

        // TODO 5: write the result back to the database (separate transactions)
        // - for each trade: onTrade (trades row, TRADE ledger transaction, cash and
        //   positions, release used reservations, both orders' remaining and status)
        // - if the incoming order ended CANCELLED (MARKET/IOC leftover, FOK not
        //   fillable, self-trade prevention), or is a MARKET BUY that reserved all
        //   spendable cash: release its unused reservation and store its status
        // Known gap until the sequencer (roadmap step 4): a crash between TODO 4 and
        // TODO 5 leaves the in-memory book and the database out of step.

        return orderRow.orderId();
    }

    void cancelOrder() {
    }

    void onTrade() {
    }
}
