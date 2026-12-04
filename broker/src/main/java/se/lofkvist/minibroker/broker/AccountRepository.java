package se.lofkvist.minibroker.broker;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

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
}
