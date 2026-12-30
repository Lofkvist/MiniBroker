package se.lofkvist.minibroker.broker.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;

import se.lofkvist.minibroker.broker.domain.Account;
import se.lofkvist.minibroker.broker.domain.AccountType;

public class AccountRepository {

    // Returns the generated account_id. ownerUserId is null for accounts nobody owns:
    // EXTERNAL and BROKER always, a CHECK constraint makes sure.
    public long insertAccount(Connection conn, AccountType type, String label, Long ownerUserId)
            throws SQLException {
        String sql = "INSERT INTO accounts (account_type, label, cash, reserved_cash, owner_user_id) "
                + "VALUES (?, ?, 0, 0, ?) RETURNING account_id";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, type.name());
            ps.setString(2, label);
            ps.setObject(3, ownerUserId, Types.BIGINT);

            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong("account_id");
            }
        }
    }

    public Optional<Account> findById(Connection conn, long accountId) throws SQLException {
        String sql = "SELECT account_id, account_type, label, cash, reserved_cash, created_at "
                + "FROM accounts WHERE account_id = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, accountId);

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }

                long id = rs.getLong("account_id");
                AccountType type = AccountType.valueOf(rs.getString("account_type"));
                String label = rs.getString("label");
                long cash = rs.getLong("cash");
                long reservedCash = rs.getLong("reserved_cash");
                Instant createdAt = rs.getTimestamp("created_at").toInstant();

                Account account = new Account(id, type, label, cash, reservedCash, createdAt);
                return Optional.of(account);
            }
        }
    }

    // Empty if there is no such account, or nobody owns it (EXTERNAL, BROKER).
    public OptionalLong findOwnerUserId(Connection conn, long accountId) throws SQLException {
        String sql = "SELECT owner_user_id FROM accounts WHERE account_id = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, accountId);

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return OptionalLong.empty();
                }
                long owner = rs.getLong("owner_user_id");
                // getLong gives 0 for NULL; wasNull tells the two apart.
                if (rs.wasNull()) {
                    return OptionalLong.empty();
                }
                return OptionalLong.of(owner);
            }
        }
    }

    // The EXTERNAL account is seeded by migration V3.
    public long findExternalAccountId(Connection conn) throws SQLException {
        String sql = "SELECT account_id FROM accounts WHERE account_type = 'EXTERNAL'";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("No EXTERNAL account");
                }
                return rs.getLong("account_id");
            }
        }
    }

    // Locks the rows of both accounts until the transaction ends, lowest id first. A
    // transaction that changes two accounts (a trade booking, a withdrawal) takes these
    // locks before touching any other row, so two such transactions on the same accounts
    // wait for each other instead of deadlocking. NO KEY UPDATE still lets other
    // transactions insert rows that reference the accounts.
    public void lockAccounts(Connection conn, long accountId, long otherAccountId) throws SQLException {
        String sql = "SELECT account_id FROM accounts WHERE account_id IN (?, ?) "
                + "ORDER BY account_id FOR NO KEY UPDATE";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, accountId);
            ps.setLong(2, otherAccountId);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    // Reading the rows is what takes the locks.
                }
            }
        }
    }

    // delta is in öre. CHECK constraints reject a CUSTOMER account going below zero.
    public void adjustCash(Connection conn, long accountId, long delta) throws SQLException {
        String sql = "UPDATE accounts SET cash = cash + ? WHERE account_id = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, delta);
            ps.setLong(2, accountId);

            int rows = ps.executeUpdate();
            if (rows != 1) {
                throw new IllegalStateException("No account with id " + accountId);
            }
        }
    }

    // delta is in öre. CHECK constraints reject going below zero or, for CUSTOMER
    // accounts, above cash.
    public void adjustReservedCash(Connection conn, long accountId, long delta) throws SQLException {
        String sql = "UPDATE accounts SET reserved_cash = reserved_cash + ? WHERE account_id = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, delta);
            ps.setLong(2, accountId);

            int rows = ps.executeUpdate();
            if (rows != 1) {
                throw new IllegalStateException("No account with id " + accountId);
            }
        }
    }
}
