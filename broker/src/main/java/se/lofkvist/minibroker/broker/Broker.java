package se.lofkvist.minibroker.broker;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

public class Broker {
    private final DataSource dataSource;
    private final AccountRepository accountRepository;
    private final LedgerRepository ledgerRepository;

    Broker(DataSource dataSource, AccountRepository accountRepository, LedgerRepository ledgerRepository) {
        this.dataSource = dataSource;
        this.accountRepository = accountRepository;
        this.ledgerRepository = ledgerRepository;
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
        // Reject amount <= 0
        if (amount <= 0) {
            throw new IllegalArgumentException("Deposit amount must be positive, was " + amount);
        }

        try (Connection conn = dataSource.getConnection()) {
            // Turn off auto-commit: one database transaction, no fragmented entries
            conn.setAutoCommit(false);
            try {
                // Load the account, check it's a CUSTOMER
                Account account = accountRepository.findById(conn, accountId)
                        .orElseThrow(() -> new IllegalArgumentException("No account with id " + accountId));
                if (account.accountType() != AccountType.CUSTOMER) {
                    throw new IllegalArgumentException(
                            "Deposits are only allowed into CUSTOMER accounts, not " + account.accountType());
                }
                // External account ID
                long externalAccountId = accountRepository.findExternalAccountId(conn);

                // Insert deposit into transaction ledger
                long transactionId = ledgerRepository.insertTransaction(conn, "DEPOSIT", externalReference);

                // Deposit into account, withdraw from external
                ledgerRepository.insertEntry(conn, transactionId, externalAccountId, "SEK", -amount);
                ledgerRepository.insertEntry(conn, transactionId, accountId, "SEK", amount);

                // Update account cash in database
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
    // The request's own values were already checked by OrderRequest's compact constructor.
    // Returns the database-generated order id.
    long placeOrder(OrderRequest request) throws SQLException {
        long orderId = 0; // TODO: replace with the id from step 3

        // Steps 1-3: one database transaction. When it commits, the order and its
        // reservation exist together; if anything fails, neither does.
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // TODO 1: validate against the database
                // - the account exists and is a CUSTOMER account (findById)
                // - the instrument exists and is ACTIVE (needs InstrumentRepository)
                // - the price is a multiple of the instrument's tick size (not for MARKET)
                // - the quantity is a multiple of the instrument's lot size

                // TODO 2: reserve what the order needs
                // - BUY: price * quantity of cash; spendable cash (cash - reserved_cash)
                //   must cover it, then reserved_cash goes up
                // - SELL: quantity shares; spendable shares (positions.quantity -
                //   reserved_quantity) must cover it, then reserved_quantity goes up
                // - Open: how much cash to reserve for a MARKET BUY (no price)
                // - Open: how shares enter the system in the first place

                // TODO 3: insert the order row (needs OrderRepository): status NEW,
                // remaining = quantity, RETURNING order_id and created_at.
                // A repeated clientOrderId for the same account is rejected by the
                // UNIQUE constraint. Open: what to store in orders.sequence for now.

                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }

        // TODO 4: match in the engine
        // - build the engine's Order from the request plus order_id and created_at
        // - find the OrderBook for request.symbol() (Open: Broker holds a
        //   Map<String, OrderBook>; trade ids from separate books collide)
        // - List<Trade> trades = orderBook.processOrder(order)

        // TODO 5: write the result back to the database (separate transactions)
        // - for each trade: onTrade (trades row, TRADE ledger transaction, cash and
        //   positions, release used reservations, both orders' remaining and status)
        // - if the incoming order ended CANCELLED (MARKET/IOC leftover, FOK not
        //   fillable, self-trade prevention): release its remaining reservation and
        //   store its status
        // Known gap until the sequencer (roadmap step 4): a crash between TODO 4 and
        // TODO 5 leaves the in-memory book and the database out of step.

        return orderId;
    }

    void cancelOrder() {
    };

    void onTrade() {
    };
}
