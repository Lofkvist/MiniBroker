package se.lofkvist.minibroker.broker.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import se.lofkvist.minibroker.broker.domain.OrderRequest;
import se.lofkvist.minibroker.broker.domain.OrderRow;
import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

public class OrderRepository {

    public OrderRow insertOrder(Connection conn, OrderRequest request) throws SQLException {
        String sql = "INSERT INTO orders (account_id, client_order_id, symbol, side, order_type, "
                + "price, quantity, remaining, status) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'NEW') "
                + "RETURNING order_id, account_id, client_order_id, symbol, side, order_type, "
                + "price, quantity, remaining, sequence, status, created_at";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, request.accountId());
            ps.setString(2, request.clientOrderId());
            ps.setString(3, request.symbol());
            ps.setString(4, request.side().name());
            ps.setString(5, request.orderType().name());
            ps.setObject(6, request.price());
            ps.setLong(7, request.quantity());
            ps.setLong(8, request.quantity());

            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return toOrderRow(rs);
            }
        }
    }

    public Optional<OrderRow> findById(Connection conn, long orderId) throws SQLException {
        String sql = "SELECT order_id, account_id, client_order_id, symbol, side, order_type, "
                + "price, quantity, remaining, sequence, status, created_at "
                + "FROM orders WHERE order_id = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, orderId);

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(toOrderRow(rs));
            }
        }
    }

    // Orders stored by placeOrder that never got a sequence and are still NEW, oldest first.
    public List<OrderRow> findNewWithoutSequence(Connection conn) throws SQLException {
        String sql = "SELECT order_id, account_id, client_order_id, symbol, side, order_type, "
                + "price, quantity, remaining, sequence, status, created_at "
                + "FROM orders WHERE sequence IS NULL AND status = 'NEW' ORDER BY order_id";

        try (PreparedStatement ps = conn.prepareStatement(sql);
                ResultSet rs = ps.executeQuery()) {
            List<OrderRow> orders = new ArrayList<>();
            while (rs.next()) {
                orders.add(toOrderRow(rs));
            }
            return orders;
        }
    }

    // Every order of the account, oldest first; empty if it has none or does not exist.
    public List<OrderRow> findByAccountId(Connection conn, long accountId) throws SQLException {
        String sql = "SELECT order_id, account_id, client_order_id, symbol, side, order_type, "
                + "price, quantity, remaining, sequence, status, created_at "
                + "FROM orders WHERE account_id = ? ORDER BY order_id";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, accountId);

            try (ResultSet rs = ps.executeQuery()) {
                List<OrderRow> orders = new ArrayList<>();
                while (rs.next()) {
                    orders.add(toOrderRow(rs));
                }
                return orders;
            }
        }
    }

    // Absolute values are safe: the engine is the only authority on an order's state.
    public void updateRemainingAndStatus(Connection conn, long orderId, long remaining, OrderStatus status)
            throws SQLException {
        String sql = "UPDATE orders SET remaining = ?, status = ? WHERE order_id = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, remaining);
            ps.setString(2, status.name());
            ps.setLong(3, orderId);

            int rows = ps.executeUpdate();
            if (rows != 1) {
                throw new IllegalStateException("No order with id " + orderId);
            }
        }
    }

    // Relative update, so the caller only needs the trade. A CANCELLED order stays
    // CANCELLED: a trade the engine made just before a cancel can be booked after it.
    public void fill(Connection conn, long orderId, long quantity) throws SQLException {
        String sql = "UPDATE orders SET remaining = remaining - ?, "
                + "status = CASE WHEN status = 'CANCELLED' THEN 'CANCELLED' "
                + "WHEN remaining - ? = 0 THEN 'FILLED' ELSE 'PARTIALLY_FILLED' END "
                + "WHERE order_id = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, quantity);
            ps.setLong(2, quantity);
            ps.setLong(3, orderId);

            int rows = ps.executeUpdate();
            if (rows != 1) {
                throw new IllegalStateException("No order with id " + orderId);
            }
        }
    }

    // Leaves remaining to fill(), since trades on the order may still be in flight.
    public void updateStatus(Connection conn, long orderId, OrderStatus status) throws SQLException {
        String sql = "UPDATE orders SET status = ? WHERE order_id = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status.name());
            ps.setLong(2, orderId);

            int rows = ps.executeUpdate();
            if (rows != 1) {
                throw new IllegalStateException("No order with id " + orderId);
            }
        }
    }

    public void updateSequence(Connection conn, long orderId, long sequence) throws SQLException {
        String sql = "UPDATE orders SET sequence = ? WHERE order_id = ? AND sequence IS NULL";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, sequence);
            ps.setLong(2, orderId);

            int rows = ps.executeUpdate();
            if (rows != 1) {
                throw new IllegalStateException("No order with id " + orderId + ", or it already has a sequence");
            }
        }
    }

    private OrderRow toOrderRow(ResultSet rs) throws SQLException {
        return new OrderRow(
                rs.getLong("order_id"),
                rs.getLong("account_id"),
                rs.getString("client_order_id"),
                rs.getString("symbol"),
                Side.valueOf(rs.getString("side")),
                OrderType.valueOf(rs.getString("order_type")),
                rs.getObject("price", Long.class),
                rs.getLong("quantity"),
                rs.getLong("remaining"),
                rs.getObject("sequence", Long.class),
                OrderStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("created_at").toInstant());
    }
}
