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

    void placeOrder() {
    };

    void cancelOrder() {
    };

    void onTrade() {
    };
}
