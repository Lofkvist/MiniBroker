package se.lofkvist.minibroker.broker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
import se.lofkvist.minibroker.broker.domain.OrderRequest;
import se.lofkvist.minibroker.broker.domain.OrderRow;
import se.lofkvist.minibroker.broker.domain.Position;
import se.lofkvist.minibroker.broker.repository.AccountRepository;
import se.lofkvist.minibroker.broker.repository.InstrumentRepository;
import se.lofkvist.minibroker.broker.repository.LedgerRepository;
import se.lofkvist.minibroker.broker.repository.OrderRepository;
import se.lofkvist.minibroker.broker.repository.PositionRepository;
import se.lofkvist.minibroker.broker.repository.TradeRepository;
import se.lofkvist.minibroker.engine.MatchingEngine;
import se.lofkvist.minibroker.engine.Order;
import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Replay;
import se.lofkvist.minibroker.engine.Sequencer;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.Trade;
import se.lofkvist.minibroker.engine.journal.JournalReader;
import se.lofkvist.minibroker.engine.journal.JournalRecord;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// Tests for Reconciler: each test leaves the database as a crash at one point of
// placeOrder or cancelOrder would, then restarts: replays the journal into a new engine
// and reconciles. Every test reconciles twice and checks the second run changes nothing.
//
// A crash is simulated by doing placeOrder's steps by hand and stopping part way. The
// live sequencer and engine keep running, as they would have up to the crash.
//
// All tests share one database, journal and sequencer, since orders.sequence is unique
// across the database. Each restart replays the whole journal, so earlier tests' records
// are reconciled again; they are already booked, so that changes nothing. Each test
// uses its own instrument and accounts.
@Testcontainers
class ReconcilerTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    @TempDir
    static Path journalDir;

    static PGSimpleDataSource dataSource;
    static Path journalPath;
    static JournalWriter journal;
    static Sequencer sequencer;
    static Broker broker;

    static final AccountRepository accountRepository = new AccountRepository();
    static final PositionRepository positionRepository = new PositionRepository();
    static final OrderRepository orderRepository = new OrderRepository();
    static final TradeRepository tradeRepository = new TradeRepository();

    // Counters for unique symbols, client order ids and external references.
    static long nextId = 1;

    @BeforeAll
    static void setUp() throws IOException {
        dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());

        Flyway.configure().dataSource(dataSource).load().migrate();

        journalPath = journalDir.resolve("journal.bin");
        journal = new JournalWriter(journalPath);
        MatchingEngine engine = new MatchingEngine();
        sequencer = new Sequencer(journal, engine, 1);
        broker = new Broker(dataSource, accountRepository, new LedgerRepository(), new InstrumentRepository(),
                positionRepository, orderRepository, tradeRepository, engine, sequencer);
    }

    @AfterAll
    static void tearDown() throws IOException {
        journal.close();
    }

    // ---- Crash before the journal write -----------------------------------------

    @Test
    void unjournaledBuyIsRejectedAndItsCashReleased() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        OrderRow buy = storeOrder(buyer, symbol, Side.BUY, OrderType.LIMIT, 100, 10);

        reconcileTwice(symbol, buyer);

        OrderRow rejected = order(buy.orderId());
        assertEquals(OrderStatus.REJECTED, rejected.status());
        assertNull(rejected.sequence());
        assertEquals(100_000, account(buyer).cash());
        assertEquals(0, account(buyer).reservedCash());
    }

    @Test
    void unjournaledSellIsRejectedAndItsSharesReleased() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100);
        OrderRow sell = storeOrder(seller, symbol, Side.SELL, OrderType.LIMIT, 100, 30);

        reconcileTwice(symbol, seller);

        assertEquals(OrderStatus.REJECTED, order(sell.orderId()).status());
        assertEquals(100, position(seller, symbol).quantity());
        assertEquals(0, position(seller, symbol).reservedQuantity());
    }

    // ---- Crash after the journal write, before booking --------------------------

    @Test
    void journaledRestingOrderGetsItsSequenceAndKeepsItsReservation() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        OrderRow buy = storeOrder(buyer, symbol, Side.BUY, OrderType.LIMIT, 100, 10);
        Sequencer.OrderResult result = sequencer.submit(toOrder(buy));

        reconcileTwice(symbol, buyer);

        OrderRow booked = order(buy.orderId());
        assertEquals(result.sequence(), booked.sequence());
        assertEquals(OrderStatus.NEW, booked.status());
        assertEquals(1_000, account(buyer).reservedCash());
    }

    @Test
    void unbookedTradeIsBooked() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100);
        long buyer = customer(100_000);
        long sellId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        OrderRow buy = storeOrder(buyer, symbol, Side.BUY, OrderType.LIMIT, 100, 10);
        sequencer.submit(toOrder(buy));

        reconcileTwice(symbol, seller, buyer);

        assertEquals(1, tradeCount(symbol));
        assertEquals(OrderStatus.FILLED, order(buy.orderId()).status());
        assertEquals(OrderStatus.FILLED, order(sellId).status());
        assertEquals(99_000, account(buyer).cash());
        assertEquals(0, account(buyer).reservedCash());
        assertEquals(10, position(buyer, symbol).quantity());
        assertEquals(1_000, account(seller).cash());
        assertEquals(90, position(seller, symbol).quantity());
        assertEquals(0, position(seller, symbol).reservedQuantity());
    }

    @Test
    void iocLeftoverIsCancelledAndItsCashReleased() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100);
        long buyer = customer(100_000);
        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 4));
        OrderRow buy = storeOrder(buyer, symbol, Side.BUY, OrderType.IOC, 100, 10);
        sequencer.submit(toOrder(buy));

        reconcileTwice(symbol, seller, buyer);

        OrderRow booked = order(buy.orderId());
        assertEquals(OrderStatus.CANCELLED, booked.status());
        assertEquals(6, booked.remaining());
        assertEquals(99_600, account(buyer).cash());
        assertEquals(0, account(buyer).reservedCash());
    }

    // ---- Crash part way through booking -----------------------------------------

    @Test
    void tradeBookedBeforeTheCrashIsNotBookedTwice() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100);
        long buyer = customer(100_000);
        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 5));
        broker.placeOrder(limit(seller, symbol, Side.SELL, 101, 5));
        OrderRow buy = storeOrder(buyer, symbol, Side.BUY, OrderType.LIMIT, 101, 10);
        Sequencer.OrderResult result = sequencer.submit(toOrder(buy));
        bookTrades(result.trades().subList(0, 1));

        reconcileTwice(symbol, seller, buyer);

        assertEquals(2, tradeCount(symbol));
        assertEquals(OrderStatus.FILLED, order(buy.orderId()).status());
        // 5 at 100 and 5 at 101; the 5 öre reserved above the second price is released.
        assertEquals(100_000 - 500 - 505, account(buyer).cash());
        assertEquals(0, account(buyer).reservedCash());
        assertEquals(10, position(buyer, symbol).quantity());
    }

    @Test
    void releaseMissingAfterTheTradesIsDone() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100);
        long buyer = customer(100_000);
        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        // Reserves 105 * 10; trades at 100, leaving 50 that only the release step frees.
        OrderRow buy = storeOrder(buyer, symbol, Side.BUY, OrderType.LIMIT, 105, 10);
        Sequencer.OrderResult result = sequencer.submit(toOrder(buy));
        bookTrades(result.trades());
        assertEquals(50, account(buyer).reservedCash());

        reconcileTwice(symbol, seller, buyer);

        assertEquals(result.sequence(), order(buy.orderId()).sequence());
        assertEquals(99_000, account(buyer).cash());
        assertEquals(0, account(buyer).reservedCash());
    }

    // ---- Crash in cancelOrder after the journal write ---------------------------

    @Test
    void journaledCancelIsApplied() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long buyId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));
        sequencer.cancel(symbol, buyId);

        reconcileTwice(symbol, buyer);

        assertEquals(OrderStatus.CANCELLED, order(buyId).status());
        assertEquals(100_000, account(buyer).cash());
        assertEquals(0, account(buyer).reservedCash());
    }

    @Test
    void journaledCancelOfAPartlyFilledOrderReleasesOnlyTheRest() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100);
        long buyer = customer(100_000);
        long sellId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 4));
        sequencer.cancel(symbol, sellId);

        reconcileTwice(symbol, seller, buyer);

        OrderRow sell = order(sellId);
        assertEquals(OrderStatus.CANCELLED, sell.status());
        assertEquals(6, sell.remaining());
        assertEquals(96, position(seller, symbol).quantity());
        assertEquals(0, position(seller, symbol).reservedQuantity());
    }

    // ---- No crash ---------------------------------------------------------------

    @Test
    void fullyBookedOrdersAreLeftAsTheyAre() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100);
        long buyer = customer(100_000);
        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 4));
        Object before = snapshot(symbol, seller, buyer);

        reconcileTwice(symbol, seller, buyer);

        assertEquals(before, snapshot(symbol, seller, buyer));
    }

    // ---- Restart ----------------------------------------------------------------

    // What Main does at startup: replay the journal into a new engine, then reconcile.
    private static void reconcile() throws IOException, SQLException {
        List<JournalRecord> records = JournalReader.readAll(journalPath);
        List<Sequencer.Result> results = Replay.run(records, new MatchingEngine());
        new Reconciler(dataSource, broker, accountRepository, positionRepository, orderRepository,
                tradeRepository).reconcile(records, results);
    }

    private static void reconcileTwice(String symbol, long... accountIds) throws IOException, SQLException {
        reconcile();
        Object afterFirst = snapshot(symbol, accountIds);

        reconcile();

        assertEquals(afterFirst, snapshot(symbol, accountIds), "second reconcile changed the database");
    }

    // ---- Crash simulation -------------------------------------------------------

    // placeOrder's first transaction: reserve and store the order, before the journal write.
    private static OrderRow storeOrder(long accountId, String symbol, Side side, OrderType type, long price,
            long quantity) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            if (side == Side.BUY) {
                accountRepository.adjustReservedCash(conn, accountId, Math.multiplyExact(price, quantity));
            } else {
                positionRepository.adjustReservedQuantity(conn, accountId, symbol, quantity);
            }
            OrderRow row = orderRepository.insertOrder(conn,
                    new OrderRequest(accountId, "client-" + nextId++, symbol, side, type, price, quantity));
            conn.commit();
            return row;
        }
    }

    private static Order toOrder(OrderRow row) {
        return new Order(row.orderId(), row.accountId(), row.clientOrderId(), row.symbol(), row.side(),
                row.orderType(), row.price(), row.quantity(), row.remaining(), row.status(), row.createdAt());
    }

    // placeOrder's per-trade transactions, without the release step that follows them.
    private static void bookTrades(List<Trade> trades) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            for (Trade trade : trades) {
                broker.onTrade(conn, trade);
                conn.commit();
            }
        }
    }

    // ---- Helpers ----------------------------------------------------------------

    private static String instrument() throws SQLException {
        String symbol = "TEST-" + nextId++;
        try (Connection conn = dataSource.getConnection()) {
            new InstrumentRepository().insertInstrument(conn, symbol, "Test instrument", 1, 1);
        }
        return symbol;
    }

    private static long customer(long cash) throws SQLException {
        long id = broker.createAccount(AccountType.CUSTOMER, "Customer");
        if (cash > 0) {
            broker.deposit(id, cash, "test-deposit-" + nextId++);
        }
        return id;
    }

    private static void giveShares(long accountId, String symbol, long quantity) throws SQLException {
        broker.transferSecuritiesIn(accountId, symbol, quantity, quantity * 50, "test-transfer-" + nextId++);
    }

    private static OrderRequest limit(long accountId, String symbol, Side side, long price, long quantity) {
        return new OrderRequest(accountId, "client-" + nextId++, symbol, side, OrderType.LIMIT, price, quantity);
    }

    private static Account account(long accountId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return accountRepository.findById(conn, accountId).orElseThrow();
        }
    }

    private static Position position(long accountId, String symbol) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return positionRepository.findByAccountIdAndSymbol(conn, accountId, symbol).orElseThrow();
        }
    }

    private static OrderRow order(long orderId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return orderRepository.findById(conn, orderId).orElseThrow();
        }
    }

    private static long tradeCount(String symbol) throws SQLException {
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM trades WHERE symbol = ?")) {
            ps.setString(1, symbol);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    // Everything reconcile can change for these accounts and this instrument.
    private static Object snapshot(String symbol, long... accountIds) throws SQLException {
        List<Object> state = new ArrayList<>();
        try (Connection conn = dataSource.getConnection()) {
            for (long accountId : accountIds) {
                state.add(accountRepository.findById(conn, accountId).orElseThrow());
                Optional<Position> position = positionRepository.findByAccountIdAndSymbol(conn, accountId, symbol);
                state.add(position);
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT order_id FROM orders WHERE account_id = ? ORDER BY order_id")) {
                    ps.setLong(1, accountId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            state.add(orderRepository.findById(conn, rs.getLong(1)).orElseThrow());
                        }
                    }
                }
            }
        }
        state.add(tradeCount(symbol));
        return state;
    }
}
