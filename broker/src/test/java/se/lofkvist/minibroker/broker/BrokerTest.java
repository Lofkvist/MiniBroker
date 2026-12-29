package se.lofkvist.minibroker.broker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import se.lofkvist.minibroker.broker.domain.Account;
import se.lofkvist.minibroker.broker.domain.AccountType;
import se.lofkvist.minibroker.broker.domain.InstrumentStatus;
import se.lofkvist.minibroker.broker.domain.Position;
import se.lofkvist.minibroker.broker.repository.AccountRepository;
import se.lofkvist.minibroker.broker.repository.InstrumentRepository;
import se.lofkvist.minibroker.broker.repository.LedgerRepository;
import se.lofkvist.minibroker.broker.repository.OrderRepository;
import se.lofkvist.minibroker.broker.repository.PositionRepository;
import se.lofkvist.minibroker.broker.repository.TradeRepository;
import se.lofkvist.minibroker.engine.MatchingEngine;
import se.lofkvist.minibroker.engine.Sequencer;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// Runs against a real, throwaway Postgres started in Docker by Testcontainers.
@Testcontainers
class BrokerTest {
    // Shared by all tests in the class.
    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    static PGSimpleDataSource dataSource;
    static Broker broker;

    @TempDir
    static Path journalDir;
    static Path journalPath;
    static JournalWriter journal;

    // For unique instrument symbols.
    static long nextSymbol = 1;

    @BeforeAll
    static void setUp() throws IOException {
        dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());

        // Same migrations as production, so the tests run against the real schema.
        Flyway.configure().dataSource(dataSource).load().migrate();

        journalPath = journalDir.resolve("journal.bin");
        journal = new JournalWriter(journalPath);
        MatchingEngine engine = new MatchingEngine();
        broker = new Broker(dataSource, new AccountRepository(), new LedgerRepository(),
                new InstrumentRepository(), new PositionRepository(), new OrderRepository(), new TradeRepository(),
                engine, new Sequencer(journal, engine, 1));
    }

    @AfterAll
    static void tearDown() throws IOException {
        journal.close();
    }

    // ---- Accounts ---------------------------------------------------------------

    @Test
    void createAccountStoresNewAccountWithZeroBalances() throws SQLException {
        long id = broker.createAccount(AccountType.CUSTOMER, "ISK");

        Account account = readAccount(id);
        assertEquals(id, account.accountId());
        assertEquals(AccountType.CUSTOMER, account.accountType());
        assertEquals("ISK", account.label());
        assertEquals(0, account.cash());
        assertEquals(0, account.reservedCash());
        assertNotNull(account.createdAt());
    }

    @Test
    void createAccountStoresCustomerAndBrokerAccounts() throws SQLException {
        for (AccountType type : new AccountType[] { AccountType.CUSTOMER, AccountType.BROKER }) {
            long id = broker.createAccount(type, "Account of type " + type);
            assertEquals(type, readAccount(id).accountType());
        }
    }

    @Test
    void createAccountRejectsSecondExternalAccount() {
        // V3 seeds the one EXTERNAL account ("Bank"); the database allows no other.
        assertThrows(SQLException.class, () -> broker.createAccount(AccountType.EXTERNAL, "Second bank"));
    }

    @Test
    void createAccountGivesEachAccountItsOwnId() throws SQLException {
        long first = broker.createAccount(AccountType.CUSTOMER, "Anna");
        long second = broker.createAccount(AccountType.CUSTOMER, "Anna"); // labels need not be unique

        assertNotEquals(first, second);
    }

    @Test
    void createAccountRejectsBlankLabel() {
        assertThrows(SQLException.class, () -> broker.createAccount(AccountType.CUSTOMER, "   "));
    }

    @Test
    void createAccountRejectsNullLabel() {
        assertThrows(SQLException.class, () -> broker.createAccount(AccountType.CUSTOMER, null));
    }

    @Test
    void rejectedAccountIsNotStored() throws SQLException {
        long before = countRows("accounts");
        assertThrows(SQLException.class, () -> broker.createAccount(AccountType.CUSTOMER, ""));
        assertEquals(before, countRows("accounts"));
    }

    // ---- Deposits ---------------------------------------------------------------
    // The EXTERNAL account is shared by all tests, so its balance is checked as a change
    // (after - before), never as an absolute value. Each test uses its own bank
    // references.

    @Test
    void depositMovesCashFromExternalToCustomer() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        long external = externalAccountId();
        long externalBefore = readAccount(external).cash();

        broker.deposit(customer, 10_000_00, "BANK-balances-1"); // 10 000 kr in öre

        assertEquals(10_000_00, readAccount(customer).cash());
        assertEquals(0, readAccount(customer).reservedCash());
        assertEquals(externalBefore - 10_000_00, readAccount(external).cash());
    }

    @Test
    void depositWritesBalancedLedgerTransaction() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        long external = externalAccountId();

        long transactionId = broker.deposit(customer, 500_00, "BANK-ledger-1");

        assertEquals("DEPOSIT", readTransactionColumn(transactionId, "type"));
        assertEquals("BANK-ledger-1", readTransactionColumn(transactionId, "external_reference"));

        List<Entry> entries = readEntries(transactionId);
        assertEquals(List.of(
                new Entry(external, "SEK", -500_00),
                new Entry(customer, "SEK", 500_00)), entries);
        assertEquals(0, entries.stream().mapToLong(Entry::amount).sum());
    }

    @Test
    void depositsAccumulate() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");

        broker.deposit(customer, 1_000_00, "BANK-accumulate-1");
        broker.deposit(customer, 250_50, "BANK-accumulate-2");

        assertEquals(1_250_50, readAccount(customer).cash());
    }

    @Test
    void depositRejectsDuplicateReferenceAndChangesNothing() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        long external = externalAccountId();
        broker.deposit(customer, 1_000_00, "BANK-duplicate-1");

        long customerBefore = readAccount(customer).cash();
        long externalBefore = readAccount(external).cash();
        long transactionsBefore = countRows("ledger_transactions");
        long entriesBefore = countRows("ledger_entries");

        // The same bank payment again: rejected by the UNIQUE constraint, then rolled back.
        assertThrows(SQLException.class, () -> broker.deposit(customer, 1_000_00, "BANK-duplicate-1"));

        assertEquals(customerBefore, readAccount(customer).cash());
        assertEquals(externalBefore, readAccount(external).cash());
        assertEquals(transactionsBefore, countRows("ledger_transactions"));
        assertEquals(entriesBefore, countRows("ledger_entries"));
    }

    @Test
    void depositRejectsZeroAndNegativeAmounts() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");

        assertThrows(IllegalArgumentException.class, () -> broker.deposit(customer, 0, "BANK-amount-1"));
        assertThrows(IllegalArgumentException.class, () -> broker.deposit(customer, -100, "BANK-amount-2"));
        assertEquals(0, readAccount(customer).cash());
    }

    @Test
    void depositRejectsUnknownAccount() {
        assertThrows(IllegalArgumentException.class,
                () -> broker.deposit(Long.MAX_VALUE, 100_00, "BANK-unknown-1"));
    }

    @Test
    void depositRejectsNonCustomerAccounts() throws SQLException {
        long brokerAccount = broker.createAccount(AccountType.BROKER, "MiniBroker fees");
        long external = externalAccountId();
        long transactionsBefore = countRows("ledger_transactions");

        assertThrows(IllegalArgumentException.class,
                () -> broker.deposit(brokerAccount, 100_00, "BANK-noncustomer-1"));
        assertThrows(IllegalArgumentException.class,
                () -> broker.deposit(external, 100_00, "BANK-noncustomer-2"));

        assertEquals(transactionsBefore, countRows("ledger_transactions"));
    }

    // ---- Withdrawals ------------------------------------------------------------

    @Test
    void withdrawalRejectsNonCustomerAccounts() throws SQLException {
        long brokerAccount = broker.createAccount(AccountType.BROKER, "MiniBroker fees");
        long external = externalAccountId();
        long transactionsBefore = countRows("ledger_transactions");

        IllegalArgumentException fromBroker = assertThrows(IllegalArgumentException.class,
                () -> broker.withdraw(brokerAccount, 100_00, "BANK-out-noncustomer-1"));
        assertThrows(IllegalArgumentException.class,
                () -> broker.withdraw(external, 100_00, "BANK-out-noncustomer-2"));

        assertEquals("Withdrawals can only be made from CUSTOMER accounts, not BROKER", fromBroker.getMessage());
        assertEquals(transactionsBefore, countRows("ledger_transactions"));
    }

    // ---- Securities transfers in ------------------------------------------------

    @Test
    void transferSecuritiesInGivesTheCustomerTheSharesAndTheirCost() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        String symbol = listInstrument();

        broker.transferSecuritiesIn(customer, symbol, 100, 5_000_00, "EUROCLEAR-gives-1");

        Position position = readPosition(customer, symbol);
        assertEquals(100, position.quantity());
        assertEquals(5_000_00, position.costBasis());
        assertEquals(0, position.reservedQuantity());
        assertEquals(0, readAccount(customer).cash()); // shares, not money
    }

    @Test
    void transferSecuritiesInWritesBalancedLedgerTransaction() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        long external = externalAccountId();
        String symbol = listInstrument();

        long transactionId = broker.transferSecuritiesIn(customer, symbol, 100, 5_000_00, "EUROCLEAR-ledger-1");

        assertEquals("SECURITIES_TRANSFER_IN", readTransactionColumn(transactionId, "type"));
        assertEquals("EUROCLEAR-ledger-1", readTransactionColumn(transactionId, "external_reference"));
        // In the symbol, not SEK: the shares move, no money does.
        List<Entry> entries = readEntries(transactionId);
        assertEquals(List.of(
                new Entry(external, symbol, -100),
                new Entry(customer, symbol, 100)), entries);
        assertEquals(0, entries.stream().mapToLong(Entry::amount).sum());
    }

    @Test
    void transfersAccumulateQuantityAndCostBasis() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        String symbol = listInstrument();

        broker.transferSecuritiesIn(customer, symbol, 100, 5_000_00, "EUROCLEAR-accumulate-1");
        broker.transferSecuritiesIn(customer, symbol, 50, 3_000_00, "EUROCLEAR-accumulate-2");

        Position position = readPosition(customer, symbol);
        assertEquals(150, position.quantity());
        assertEquals(8_000_00, position.costBasis());
    }

    @Test
    void transferSecuritiesInAcceptsZeroCost() throws SQLException {
        // E.g. shares received as a gift: owned, but nothing was paid for them.
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        String symbol = listInstrument();

        broker.transferSecuritiesIn(customer, symbol, 10, 0, "EUROCLEAR-zerocost-1");

        assertEquals(10, readPosition(customer, symbol).quantity());
        assertEquals(0, readPosition(customer, symbol).costBasis());
    }

    @Test
    void transferSecuritiesInAcceptsHaltedInstrument() throws SQLException {
        // A transfer is not trading, so a trading halt does not stop it.
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        String symbol = listInstrument();
        try (Connection conn = dataSource.getConnection()) {
            new InstrumentRepository().updateStatus(conn, symbol, InstrumentStatus.HALTED);
        }

        broker.transferSecuritiesIn(customer, symbol, 10, 1_000_00, "EUROCLEAR-halted-1");

        assertEquals(10, readPosition(customer, symbol).quantity());
    }

    @Test
    void transferSecuritiesInRejectsDuplicateReferenceAndChangesNothing() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        String symbol = listInstrument();
        broker.transferSecuritiesIn(customer, symbol, 100, 5_000_00, "EUROCLEAR-duplicate-1");

        long transactionsBefore = countRows("ledger_transactions");
        long entriesBefore = countRows("ledger_entries");

        // The same Euroclear transfer again: rejected by the UNIQUE constraint, then
        // rolled back.
        assertThrows(SQLException.class,
                () -> broker.transferSecuritiesIn(customer, symbol, 100, 5_000_00, "EUROCLEAR-duplicate-1"));

        assertEquals(100, readPosition(customer, symbol).quantity());
        assertEquals(5_000_00, readPosition(customer, symbol).costBasis());
        assertEquals(transactionsBefore, countRows("ledger_transactions"));
        assertEquals(entriesBefore, countRows("ledger_entries"));
    }

    @Test
    void transferSecuritiesInRejectsBadQuantityAndCost() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        String symbol = listInstrument();

        assertThrows(IllegalArgumentException.class,
                () -> broker.transferSecuritiesIn(customer, symbol, 0, 100_00, "EUROCLEAR-bad-1"));
        assertThrows(IllegalArgumentException.class,
                () -> broker.transferSecuritiesIn(customer, symbol, -10, 100_00, "EUROCLEAR-bad-2"));
        assertThrows(IllegalArgumentException.class,
                () -> broker.transferSecuritiesIn(customer, symbol, 10, -1, "EUROCLEAR-bad-3"));
        assertEquals(0, countPositions(customer));
    }

    @Test
    void transferSecuritiesInRejectsUnknownInstrument() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        long transactionsBefore = countRows("ledger_transactions");

        assertThrows(IllegalArgumentException.class,
                () -> broker.transferSecuritiesIn(customer, "NO-SUCH", 10, 100_00, "EUROCLEAR-unknown-1"));

        assertEquals(transactionsBefore, countRows("ledger_transactions"));
        assertEquals(0, countPositions(customer));
    }

    @Test
    void transferSecuritiesInRejectsUnknownAccount() throws SQLException {
        String symbol = listInstrument();

        assertThrows(IllegalArgumentException.class,
                () -> broker.transferSecuritiesIn(Long.MAX_VALUE, symbol, 10, 100_00, "EUROCLEAR-unknown-2"));
    }

    @Test
    void transferSecuritiesInRejectsNonCustomerAccounts() throws SQLException {
        long brokerAccount = broker.createAccount(AccountType.BROKER, "MiniBroker fees");
        long external = externalAccountId();
        String symbol = listInstrument();
        long transactionsBefore = countRows("ledger_transactions");

        assertThrows(IllegalArgumentException.class,
                () -> broker.transferSecuritiesIn(brokerAccount, symbol, 10, 100_00, "EUROCLEAR-noncustomer-1"));
        assertThrows(IllegalArgumentException.class,
                () -> broker.transferSecuritiesIn(external, symbol, 10, 100_00, "EUROCLEAR-noncustomer-2"));

        assertEquals(transactionsBefore, countRows("ledger_transactions"));
        assertEquals(0, countPositions(brokerAccount));
        assertEquals(0, countPositions(external));
    }

    // ---- Securities transfers out -----------------------------------------------

    @Test
    void transferSecuritiesOutWritesBalancedLedgerTransaction() throws SQLException {
        long customer = broker.createAccount(AccountType.CUSTOMER, "ISK");
        long external = externalAccountId();
        String symbol = listInstrument();
        broker.transferSecuritiesIn(customer, symbol, 100, 5_000_00, "EUROCLEAR-out-ledger-in");

        long transactionId = broker.transferSecuritiesOut(customer, symbol, 30, "EUROCLEAR-out-ledger-1");

        assertEquals("SECURITIES_TRANSFER_OUT", readTransactionColumn(transactionId, "type"));
        assertEquals("EUROCLEAR-out-ledger-1", readTransactionColumn(transactionId, "external_reference"));
        assertEquals(List.of(
                new Entry(customer, symbol, -30),
                new Entry(external, symbol, 30)), readEntries(transactionId));
    }

    @Test
    void transferSecuritiesOutRejectsNonCustomerAccounts() throws SQLException {
        long brokerAccount = broker.createAccount(AccountType.BROKER, "MiniBroker fees");
        long external = externalAccountId();
        String symbol = listInstrument();
        long transactionsBefore = countRows("ledger_transactions");

        IllegalArgumentException fromBroker = assertThrows(IllegalArgumentException.class,
                () -> broker.transferSecuritiesOut(brokerAccount, symbol, 10, "EUROCLEAR-out-noncustomer-1"));
        assertThrows(IllegalArgumentException.class,
                () -> broker.transferSecuritiesOut(external, symbol, 10, "EUROCLEAR-out-noncustomer-2"));

        // The account is checked before the position, so the reason given is the right one.
        assertEquals("Securities can only be transferred out of CUSTOMER accounts, not BROKER",
                fromBroker.getMessage());
        assertEquals(transactionsBefore, countRows("ledger_transactions"));
    }

    // ---- Helpers ----------------------------------------------------------------
    // Read straight from the database, so the tests check what was actually stored.
    private static Account readAccount(long id) throws SQLException {
        String sql = "SELECT account_id, account_type, label, cash, reserved_cash, created_at "
                + "FROM accounts WHERE account_id = ?";
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "no account with id " + id);
                return new Account(
                        rs.getLong("account_id"),
                        AccountType.valueOf(rs.getString("account_type")),
                        rs.getString("label"),
                        rs.getLong("cash"),
                        rs.getLong("reserved_cash"),
                        rs.getTimestamp("created_at").toInstant());
            }
        }
    }

    // table is always a constant from the tests, never user input, so concatenating it is safe.
    private static long countRows(String table) throws SQLException {
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM " + table);
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static long externalAccountId() throws SQLException {
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(
                        "SELECT account_id FROM accounts WHERE account_type = 'EXTERNAL'");
                ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next(), "no EXTERNAL account");
            return rs.getLong(1);
        }
    }

    // column is always a constant from the tests ("type", "external_reference").
    private static String readTransactionColumn(long transactionId, String column) throws SQLException {
        String sql = "SELECT " + column + " FROM ledger_transactions WHERE transaction_id = ?";
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, transactionId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "no ledger transaction with id " + transactionId);
                return rs.getString(1);
            }
        }
    }

    // One ledger_entries row, as the tests compare it.
    private record Entry(long accountId, String asset, long amount) {
    }

    // The entries of one transaction, negative amounts first.
    private static List<Entry> readEntries(long transactionId) throws SQLException {
        String sql = "SELECT account_id, asset, amount FROM ledger_entries "
                + "WHERE transaction_id = ? ORDER BY amount";
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setLong(1, transactionId);
            try (ResultSet rs = ps.executeQuery()) {
                List<Entry> entries = new ArrayList<>();
                while (rs.next()) {
                    entries.add(new Entry(rs.getLong("account_id"), rs.getString("asset"), rs.getLong("amount")));
                }
                return entries;
            }
        }
    }

    // A new ACTIVE instrument with a fresh symbol, so tests never share one.
    private static String listInstrument() throws SQLException {
        String symbol = "TEST-" + nextSymbol++;
        try (Connection conn = dataSource.getConnection()) {
            new InstrumentRepository().insertInstrument(conn, symbol, "Test instrument", 1, 1);
        }
        return symbol;
    }

    private static Position readPosition(long accountId, String symbol) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new PositionRepository().findByAccountIdAndSymbol(conn, accountId, symbol).orElseThrow();
        }
    }

    private static long countPositions(long accountId) throws SQLException {
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM positions WHERE account_id = ?")) {
            ps.setLong(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
