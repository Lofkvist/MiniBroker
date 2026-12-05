package se.lofkvist.minibroker.broker;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

// SQL for the double-entry ledger: ledger_transactions and ledger_entries.
public class LedgerRepository {

    // Inserts one ledger transaction and returns its database-generated
    // transaction_id.
    // type is 'DEPOSIT', 'WITHDRAWAL', 'TRADE' or 'FEE'; externalReference is the
    // bank's
    // payment id for DEPOSIT/WITHDRAWAL, and null otherwise.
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
