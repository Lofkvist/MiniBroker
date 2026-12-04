package se.lofkvist.minibroker.broker;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

public class Broker {
    private final DataSource dataSource;
    private final AccountRepository accountRepository;

    Broker(DataSource dataSource, AccountRepository accountRepository) {
        this.dataSource = dataSource;
        this.accountRepository = accountRepository;
    }

    // Opens a new account with zero cash and returns its database-generated id.
    long createAccount(AccountType type, String label) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return accountRepository.insertAccount(conn, type, label);
        }
    }

    void placeOrder() {
    };

    void cancelOrder() {
    };

    void onTrade() {
    };
}
