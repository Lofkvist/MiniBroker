package se.lofkvist.minibroker.broker.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

import se.lofkvist.minibroker.broker.domain.Position;

// The EXTERNAL account has no positions; its share balance is in the ledger.
public class PositionRepository {

    public Optional<Position> findByAccountAndSymbol(Connection conn, long accountId, String symbol)
            throws SQLException {
        String sql = "SELECT position_id, account_id, symbol, quantity, cost_basis, reserved_quantity "
                + "FROM positions WHERE account_id = ? AND symbol = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, accountId);
            ps.setString(2, symbol);

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }

                long id = rs.getLong("position_id");
                long returnedAccountId = rs.getLong("account_id");
                String returnedSymbol = rs.getString("symbol");
                long quantity = rs.getLong("quantity");
                long costBasis = rs.getLong("cost_basis");
                long reservedQuantity = rs.getLong("reserved_quantity");

                Position position = new Position(id, returnedAccountId, returnedSymbol, quantity,
                        costBasis, reservedQuantity);
                return Optional.of(position);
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
}
