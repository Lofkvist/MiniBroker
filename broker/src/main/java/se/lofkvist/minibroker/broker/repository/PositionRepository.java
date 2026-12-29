package se.lofkvist.minibroker.broker.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import se.lofkvist.minibroker.broker.domain.Position;

// The EXTERNAL account has no positions; its share balance is in the ledger.
public class PositionRepository {

    public Optional<Position> findByAccountIdAndSymbol(Connection conn, long accountId, String symbol)
            throws SQLException {
        return selectOne(conn, accountId, symbol, "");
    }

    // Like findByAccountIdAndSymbol, and locks the row until the transaction ends, so two
    // transactions that check spendable shares before removing them take turns. If the row
    // was changed while waiting, the result is the row as committed.
    public Optional<Position> lockByAccountIdAndSymbol(Connection conn, long accountId, String symbol)
            throws SQLException {
        return selectOne(conn, accountId, symbol, " FOR NO KEY UPDATE");
    }

    private Optional<Position> selectOne(Connection conn, long accountId, String symbol, String lockClause)
            throws SQLException {
        String sql = "SELECT position_id, account_id, symbol, quantity, cost_basis, reserved_quantity "
                + "FROM positions WHERE account_id = ? AND symbol = ?" + lockClause;

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, accountId);
            ps.setString(2, symbol);

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(toPosition(rs));
            }
        }
    }

    // Every position of the account by symbol, including those sold down to zero; empty if
    // it has none or does not exist.
    public List<Position> findByAccountId(Connection conn, long accountId) throws SQLException {
        String sql = "SELECT position_id, account_id, symbol, quantity, cost_basis, reserved_quantity "
                + "FROM positions WHERE account_id = ? ORDER BY symbol";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, accountId);

            try (ResultSet rs = ps.executeQuery()) {
                List<Position> positions = new ArrayList<>();
                while (rs.next()) {
                    positions.add(toPosition(rs));
                }
                return positions;
            }
        }
    }

    // cost is the total in öre. Creates the position if the account has none yet.
    public void addShares(Connection conn, long accountId, String symbol, long quantity, long cost)
            throws SQLException {
        String sql = "INSERT INTO positions (account_id, symbol, quantity, cost_basis, reserved_quantity) "
                + "VALUES (?, ?, ?, ?, 0) "
                + "ON CONFLICT (account_id, symbol) "
                + "DO UPDATE SET quantity = positions.quantity + EXCLUDED.quantity, "
                + "cost_basis = positions.cost_basis + EXCLUDED.cost_basis";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, accountId);
            ps.setString(2, symbol);
            ps.setLong(3, quantity);
            ps.setLong(4, cost);
            ps.executeUpdate();
        }
    }

    public void adjustReservedQuantity(Connection conn, long accountId, String symbol, long delta)
            throws SQLException {
        String sql = "UPDATE positions SET reserved_quantity = reserved_quantity + ? "
                + "WHERE account_id = ? AND symbol = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, delta);
            ps.setLong(2, accountId);
            ps.setString(3, symbol);

            int rows = ps.executeUpdate();
            if (rows != 1) {
                throw new IllegalStateException("Account " + accountId + " has no position in " + symbol);
            }
        }
    }

    // cost_basis follows the average cost method (genomsnittsmetoden). A position that
    // reaches zero is kept. Callers must release the reservation first, since
    // reserved_quantity <= quantity is checked after every statement.
    public void removeShares(Connection conn, long accountId, String symbol, long quantity)
            throws SQLException {
        // SET expressions see the pre-update row, so the division uses the quantity
        // before the sale. Selling the last share removes exactly the whole cost_basis.
        String sql = "UPDATE positions "
                + "SET quantity = quantity - ?, cost_basis = cost_basis - (cost_basis * ? / quantity) "
                + "WHERE account_id = ? AND symbol = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, quantity);
            ps.setLong(2, quantity);
            ps.setLong(3, accountId);
            ps.setString(4, symbol);

            int rows = ps.executeUpdate();
            if (rows != 1) {
                throw new IllegalStateException("Account " + accountId + " has no position in " + symbol);
            }
        }
    }

    private static Position toPosition(ResultSet rs) throws SQLException {
        return new Position(
                rs.getLong("position_id"),
                rs.getLong("account_id"),
                rs.getString("symbol"),
                rs.getLong("quantity"),
                rs.getLong("cost_basis"),
                rs.getLong("reserved_quantity"));
    }
}
