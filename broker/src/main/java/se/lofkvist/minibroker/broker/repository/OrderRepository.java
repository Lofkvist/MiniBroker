package se.lofkvist.minibroker.broker.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

import se.lofkvist.minibroker.broker.domain.OrderRequest;
import se.lofkvist.minibroker.broker.domain.OrderRow;
import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

// SQL for the orders table.
public class OrderRepository {

    // Inserts a new order (status NEW, nothing filled yet) and returns the stored row,
    // including the database-generated order_id and created_at.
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
            ps.setObject(6, request.price()); // setObject stores SQL NULL for a null price (MARKET)
            ps.setLong(7, request.quantity());
            ps.setLong(8, request.quantity()); // remaining = quantity: nothing filled yet

            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return toOrderRow(rs);
            }
        }
    }

    // Returns the order, or empty if there is no order with this id.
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

    // Copies the engine's view of an order into its row: remaining and status always
    // change together (a fill lowers remaining and sets PARTIALLY_FILLED or FILLED; a
    // cancel sets CANCELLED). Absolute values are safe here: the engine is the only
    // authority on an order's state.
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

    // Records that quantity of the order traded: lowers remaining by quantity and sets
    // status FILLED if nothing is left, otherwise PARTIALLY_FILLED. A relative update
    // (like cash = cash + ?), so the caller only needs the trade, not the order.
    // In SET, "remaining" means the value before this update, so both lines see the
    // same old value.
    // A CANCELLED order stays CANCELLED: a trade the engine made just before a cancel
    // can be booked after the cancel was stored.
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

    // Sets only the status, leaving remaining to fill(). Used to store a cancel while
    // trades on the order may still be on their way to the database.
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

    // Reads the current row of rs into an OrderRow. Shared by every method that reads
    // orders, so the column mapping exists in one place.
    private OrderRow toOrderRow(ResultSet rs) throws SQLException {
        return new OrderRow(
                rs.getLong("order_id"),
                rs.getLong("account_id"),
                rs.getString("client_order_id"),
                rs.getString("symbol"),
                Side.valueOf(rs.getString("side")),
                OrderType.valueOf(rs.getString("order_type")),
                rs.getObject("price", Long.class), // null for MARKET; getLong would give 0
                rs.getLong("quantity"),
                rs.getLong("remaining"),
                rs.getObject("sequence", Long.class), // null until the sequencer exists
                OrderStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("created_at").toInstant());
    }
}
