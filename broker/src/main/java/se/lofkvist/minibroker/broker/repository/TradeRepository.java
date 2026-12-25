package se.lofkvist.minibroker.broker.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;

import se.lofkvist.minibroker.engine.Trade;

// Trades as the engine made them. trade_id comes from the engine, not the database, so
// a replayed trade has the same id and the primary key stops it being stored twice.
public class TradeRepository {

    public void insertTrade(Connection conn, Trade trade) throws SQLException {
        String sql = "INSERT INTO trades (trade_id, buy_order_id, sell_order_id, buy_account_id, "
                + "sell_account_id, symbol, price, quantity, executed_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, trade.tradeId());
            ps.setLong(2, trade.buyOrderId());
            ps.setLong(3, trade.sellOrderId());
            ps.setLong(4, trade.buyAccountId());
            ps.setLong(5, trade.sellAccountId());
            ps.setString(6, trade.symbol());
            ps.setLong(7, trade.price());
            ps.setLong(8, trade.quantity());
            ps.setTimestamp(9, Timestamp.from(trade.executedAt()));

            ps.executeUpdate();
        }
    }

    public boolean exists(Connection conn, long tradeId) throws SQLException {
        String sql = "SELECT 1 FROM trades WHERE trade_id = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, tradeId);

            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
}
