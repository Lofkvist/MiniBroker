package se.lofkvist.minibroker.broker.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

// SQL for the double-entry ledger: ledger_transactions and ledger_entries.
public class LedgerRepository {

    // Inserts one ledger transaction and returns its database-generated transaction_id.
    // type is 'DEPOSIT', 'WITHDRAWAL', 'SECURITIES_TRANSFER_IN' or 'FEE'; a TRADE
    // needs a trade_id, so it uses insertTradeTransaction instead.
    // externalReference is the outside party's id (bank payment or Euroclear
    // transfer) for DEPOSIT, WITHDRAWAL and SECURITIES_TRANSFER_IN, and null otherwise.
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

    // Inserts the TRADE ledger transaction for one trade and returns its
    // transaction_id. The trades row must already exist (trade_id references it), and
    // the UNIQUE constraint on trade_id means a trade can only be booked once.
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

    // Inserts one entry of a transaction: amount (in öre for 'SEK', or number of
    // shares for a symbol) is positive when the account receives, negative when it
    // gives. The entries of one transaction must sum to zero per asset.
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
