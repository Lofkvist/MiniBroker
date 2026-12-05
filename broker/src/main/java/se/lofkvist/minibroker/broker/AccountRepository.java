package se.lofkvist.minibroker.broker;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;

public class AccountRepository {
    public long insertAccount(Connection conn, AccountType type, String label) throws SQLException {
        String sql = "INSERT INTO accounts (account_type, label, cash, reserved_cash) "
                + "VALUES (?, ?, 0, 0) RETURNING account_id";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, type.name());
            ps.setString(2, label);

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
                    return Optional.empty(); // no account with this id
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

    public long findExternalAccountId(Connection conn) throws SQLException {
        String sql = " SELECT account_id FROM accounts WHERE account_type = 'EXTERNAL'";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new IllegalStateException("No EXTERNAL account found; has migration V3 run?");
                }
                return rs.getLong("account_id");
            }
        }
    }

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
}
