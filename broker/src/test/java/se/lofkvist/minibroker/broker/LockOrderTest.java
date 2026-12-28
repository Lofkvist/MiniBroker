package se.lofkvist.minibroker.broker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import se.lofkvist.minibroker.broker.domain.AccountType;
import se.lofkvist.minibroker.broker.domain.OrderRequest;
import se.lofkvist.minibroker.broker.domain.OrderRow;
import se.lofkvist.minibroker.broker.repository.AccountRepository;
import se.lofkvist.minibroker.broker.repository.InstrumentRepository;
import se.lofkvist.minibroker.broker.repository.LedgerRepository;
import se.lofkvist.minibroker.broker.repository.OrderRepository;
import se.lofkvist.minibroker.broker.repository.PositionRepository;
import se.lofkvist.minibroker.broker.repository.TradeRepository;
import se.lofkvist.minibroker.engine.MatchingEngine;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Sequencer;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.Trade;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// The lock order of transactions that change two accounts, which is what keeps two of
// them on the same accounts from deadlocking: each locks both accounts, lowest id first,
// before it touches any other row. Load tests find a deadlock only by luck, so each test
// holds a lock itself and looks at what the waiting transaction has already locked.
// Shares one database; each test uses its own accounts.
@Testcontainers
class LockOrderTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @TempDir
    static Path journalDir;

    static PGSimpleDataSource dataSource;
    static JournalWriter journal;
    static Broker broker;

    @BeforeAll
    static void setUp() throws IOException {
        dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());

        Flyway.configure().dataSource(dataSource).load().migrate();

        journal = new JournalWriter(journalDir.resolve("journal.bin"));
        MatchingEngine engine = new MatchingEngine();
        broker = new Broker(dataSource, new AccountRepository(), new LedgerRepository(), new InstrumentRepository(),
                new PositionRepository(), new OrderRepository(), new TradeRepository(), engine,
                new Sequencer(journal, engine, 1));
    }

    @AfterAll
    static void tearDown() throws IOException {
        journal.close();
    }

    @Test
    void bookingWaitingForTheLowerAccountHoldsNoLockOnTheHigherOne() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            new InstrumentRepository().insertInstrument(conn, "LOCK-1", "Test instrument", 1, 1);
        }
        long low = broker.createAccount(AccountType.CUSTOMER, "Seller");
        long high = broker.createAccount(AccountType.CUSTOMER, "Buyer");
        broker.transferSecuritiesIn(low, "LOCK-1", 1, 100, "lock-transfer-1");
        broker.deposit(high, 100, "lock-deposit-1");
        OrderRow sell = storeOrder(low, Side.SELL);
        OrderRow buy = storeOrder(high, Side.BUY);
        // The buyer has the higher id: a booking that started with the buyer's rows would
        // lock high before it reached low.
        Trade trade = new Trade(1, buy.orderId(), sell.orderId(), high, low, "LOCK-1", 100, 1, Instant.now());

        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            lockAccount(holder, low);

            CompletableFuture<Void> booking = CompletableFuture.runAsync(() -> book(trade));
            awaitBlockedOnLock();

            // Fails with a lock timeout if the waiting booking already holds high.
            try (Connection probe = dataSource.getConnection()) {
                probe.setAutoCommit(false);
                try (Statement statement = probe.createStatement()) {
                    statement.execute("SET LOCAL lock_timeout = '2s'");
                }
                assertDoesNotThrow(() -> lockAccount(probe, high), "the waiting booking holds the higher account");
                probe.rollback();
            }

            holder.rollback();
            booking.get(10, TimeUnit.SECONDS);
        }

        assertEquals(100, broker.getAccount(low).account().cash());
        assertTrue(broker.getAccount(high).positions().stream().anyMatch(p -> p.quantity() == 1));
    }

    @Test
    void withdrawalWaitingForExternalHoldsNoLockOnTheCustomer() throws Exception {
        // A deposit changes EXTERNAL before the customer. A withdrawal doing it the other
        // way round would deadlock with a deposit to the same customer. EXTERNAL has the
        // lowest id, so lockAccounts takes it first.
        long customer = broker.createAccount(AccountType.CUSTOMER, "Customer");
        broker.deposit(customer, 1_000, "lock-deposit-2");
        long external;
        try (Connection conn = dataSource.getConnection()) {
            external = new AccountRepository().findExternalAccountId(conn);
        }

        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            lockAccount(holder, external);

            CompletableFuture<Long> withdrawal = CompletableFuture.supplyAsync(() -> {
                try {
                    return broker.withdraw(customer, 100, "lock-withdrawal-1");
                } catch (SQLException e) {
                    throw new RuntimeException(e);
                }
            });
            awaitBlockedOnLock();

            // Fails with a lock timeout if the waiting withdrawal already holds the customer.
            try (Connection probe = dataSource.getConnection()) {
                probe.setAutoCommit(false);
                try (Statement statement = probe.createStatement()) {
                    statement.execute("SET LOCAL lock_timeout = '2s'");
                }
                assertDoesNotThrow(() -> lockAccount(probe, customer), "the waiting withdrawal holds the customer");
                probe.rollback();
            }

            holder.rollback();
            withdrawal.get(10, TimeUnit.SECONDS);
        }

        assertEquals(900, broker.getAccount(customer).account().cash());
    }

    // ---- Helpers ----------------------------------------------------------------

    // placeOrder's first transaction: reserve and store a LIMIT order of 1 at 100.
    private static OrderRow storeOrder(long accountId, Side side) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            if (side == Side.BUY) {
                new AccountRepository().adjustReservedCash(conn, accountId, 100);
            } else {
                new PositionRepository().adjustReservedQuantity(conn, accountId, "LOCK-1", 1);
            }
            OrderRow row = new OrderRepository().insertOrder(conn,
                    new OrderRequest(accountId, "lock-" + side, "LOCK-1", side, OrderType.LIMIT, 100L, 1));
            conn.commit();
            return row;
        }
    }

    private static void book(Trade trade) {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            broker.onTrade(conn, trade);
            conn.commit();
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    private static void lockAccount(Connection conn, long accountId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT account_id FROM accounts WHERE account_id = ? FOR NO KEY UPDATE")) {
            ps.setLong(1, accountId);
            ps.executeQuery().close();
        }
    }

    // Waits until some session is waiting for a row lock, which is the booking.
    private static void awaitBlockedOnLock() throws Exception {
        String sql = "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'";
        for (int attempt = 0; attempt < 100; attempt++) {
            try (Connection conn = dataSource.getConnection();
                    PreparedStatement ps = conn.prepareStatement(sql);
                    ResultSet rs = ps.executeQuery()) {
                rs.next();
                if (rs.getLong(1) > 0) {
                    return;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the booking never waited for the held lock");
    }
}
