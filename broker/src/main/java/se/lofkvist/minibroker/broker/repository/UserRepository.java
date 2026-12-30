package se.lofkvist.minibroker.broker.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

import se.lofkvist.minibroker.broker.domain.Role;
import se.lofkvist.minibroker.broker.domain.User;

public class UserRepository {

    // Returns the generated user_id. A taken username is a unique violation.
    public long insertUser(Connection conn, String username, String passwordHash, Role role) throws SQLException {
        String sql = "INSERT INTO users (username, password_hash, role) VALUES (?, ?, ?) RETURNING user_id";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            ps.setString(2, passwordHash);
            ps.setString(3, role.name());

            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong("user_id");
            }
        }
    }

    // Creates the OPERATOR user, or sets the password of the one that exists. Returns
    // false, and changes nothing, if the username belongs to a CUSTOMER.
    public boolean saveOperator(Connection conn, String username, String passwordHash) throws SQLException {
        String sql = "INSERT INTO users (username, password_hash, role) VALUES (?, ?, 'OPERATOR') "
                + "ON CONFLICT (username) DO UPDATE SET password_hash = EXCLUDED.password_hash "
                + "WHERE users.role = 'OPERATOR'";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            ps.setString(2, passwordHash);
            return ps.executeUpdate() == 1;
        }
    }

    public Optional<User> findByUsername(Connection conn, String username) throws SQLException {
        String sql = "SELECT user_id, username, password_hash, role, created_at FROM users WHERE username = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new User(
                        rs.getLong("user_id"),
                        rs.getString("username"),
                        rs.getString("password_hash"),
                        Role.valueOf(rs.getString("role")),
                        rs.getTimestamp("created_at").toInstant()));
            }
        }
    }
}
