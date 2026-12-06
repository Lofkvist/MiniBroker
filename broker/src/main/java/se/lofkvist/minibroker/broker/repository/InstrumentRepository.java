package se.lofkvist.minibroker.broker.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

import se.lofkvist.minibroker.broker.domain.Instrument;
import se.lofkvist.minibroker.broker.domain.InstrumentStatus;

// SQL for the instruments table.
public class InstrumentRepository {

    // Lists a new instrument; it starts out ACTIVE. symbol is the primary key, so
    // nothing needs to be returned.
    public void insertInstrument(Connection conn, String symbol, String name, long tickSize, long lotSize)
            throws SQLException {
        String sql = "INSERT INTO instruments (symbol, name, tick_size, lot_size, status) "
                + "VALUES (?, ?, ?, ?, 'ACTIVE')";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, symbol);
            ps.setString(2, name);
            ps.setLong(3, tickSize);
            ps.setLong(4, lotSize);

            ps.executeUpdate();
        }
    }

    // Returns the instrument, or empty if no instrument has this symbol. The symbol is
    // the instrument's id (the table's primary key).
    public Optional<Instrument> findById(Connection conn, String symbol) throws SQLException {
        String sql = "SELECT symbol, name, tick_size, lot_size, status "
                + "FROM instruments WHERE symbol = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, symbol);

            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }

                String returnedSymbol = rs.getString("symbol");
                String name = rs.getString("name");
                long tickSize = rs.getLong("tick_size");
                long lotSize = rs.getLong("lot_size");
                InstrumentStatus status = InstrumentStatus.valueOf(rs.getString("status"));

                return Optional.of(new Instrument(returnedSymbol, name, tickSize, lotSize, status));
            }
        }
    }

    // Sets the instrument's status, e.g. HALTED to suspend trading.
    public void updateStatus(Connection conn, String symbol, InstrumentStatus status) throws SQLException {
        String sql = "UPDATE instruments SET status = ? WHERE symbol = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, status.name());
            ps.setString(2, symbol);

            int rows = ps.executeUpdate();
            if (rows != 1) {
                throw new IllegalStateException("No instrument with symbol " + symbol);
            }
        }
    }
}
