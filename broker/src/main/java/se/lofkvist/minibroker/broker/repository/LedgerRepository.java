package se.lofkvist.minibroker.broker.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

// Double-entry ledger: ledger_transactions and ledger_entries.
public class LedgerRepository {

    // For every type except TRADE, which uses insertTradeTransaction. externalReference
    // is required for DEPOSIT, WITHDRAWAL and SECURITIES_TRANSFER_IN, and null otherwise.
    public long insertTransaction(Connection conn, String type, String externalReference) throws SQLException {
        String sql = "INSERT INTO ledger_transactions (type, external_reference) "
                + "VALUES (?, ?) RETURNING transaction_id";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, type);
            ps.setString(2, externalReference);

            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong("transaction_id");
            }
        }
    }

    // The trades row must already exist. UNIQUE (trade_id) prevents booking a trade twice.
    public long insertTradeTransaction(Connection conn, long tradeId) throws SQLException {
        String sql = "INSERT INTO ledger_transactions (type, trade_id) "
                + "VALUES ('TRADE', ?) RETURNING transaction_id";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, tradeId);

            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong("transaction_id");
            }
        }
    }

    // amount is in öre for 'SEK' and in shares for a symbol; positive when the account
    // receives. A transaction's entries must sum to zero per asset.
    public void insertEntry(Connection conn, long transactionId, long accountId, String asset, long amount)
            throws SQLException {
        String sql = "INSERT INTO ledger_entries (transaction_id, account_id, asset, amount) "
                + "VALUES (?, ?, ?, ?)";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, transactionId);
            ps.setLong(2, accountId);
            ps.setString(3, asset);
            ps.setLong(4, amount);

            ps.executeUpdate();
        }
    }
}
