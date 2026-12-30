package se.lofkvist.minibroker.broker.security;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.OptionalLong;

import javax.sql.DataSource;

import org.springframework.security.core.Authentication;

import se.lofkvist.minibroker.broker.repository.AccountRepository;

// Decides whether the logged-in user may reach an account. Every request under
// /accounts/{accountId} passes through owns() before it reaches a controller.
public class AccountAccess {

    private final DataSource dataSource;
    private final AccountRepository accountRepository;

    public AccountAccess(DataSource dataSource, AccountRepository accountRepository) {
        this.dataSource = dataSource;
        this.accountRepository = accountRepository;
    }

    // True only if the account exists and belongs to the user of the token. A missing
    // account and another user's account both give false, so ids are not revealed.
    public boolean owns(Authentication authentication, long accountId) throws SQLException {
        // The token's subject is the user id.
        long userId = Long.parseLong(authentication.getName());
        try (Connection conn = dataSource.getConnection()) {
            OptionalLong owner = accountRepository.findOwnerUserId(conn, accountId);
            return owner.isPresent() && owner.getAsLong() == userId;
        }
    }
}
