package se.lofkvist.minibroker.broker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Sequencer;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.journal.JournalReader;
import se.lofkvist.minibroker.engine.journal.JournalRecord;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// Tests for Broker.placeOrder and Broker.cancelOrder: validation, reservations,
// matching, booking trades and cancelling.
//
// All tests share one database, one MatchingEngine and one journal, so nothing is
// reset between them. Each test therefore uses its own accounts and its own instrument
// (a fresh symbol), so its order book starts empty and no other test's orders can
// match it.
@Testcontainers
class PlaceOrderTest {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    static PGSimpleDataSource dataSource;
    static Broker broker;

    @TempDir
    static Path journalDir;
    static Path journalPath;
    static JournalWriter journal;

    // Counters for unique symbols, client order ids and deposit references.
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
        MatchingEngine engine = new MatchingEngine(1);
        broker = new Broker(dataSource, new AccountRepository(), new LedgerRepository(),
                new InstrumentRepository(), new PositionRepository(), new OrderRepository(), new TradeRepository(),
                engine, new Sequencer(journal, engine, 1));
    }

    @AfterAll
    static void tearDown() throws IOException {
        journal.close();
    }

    // ---- Rejected orders --------------------------------------------------------

    @Test
    void marketBuyWithNoAsksIsRejected() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);

        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(market(buyer, symbol, Side.BUY, 10)));

        assertEquals(0, countOrders(buyer));
        assertEquals(0, account(buyer).reservedCash());
    }

    @Test
    void marketBuyNeedingMoreThanSpendableCashIsRejected() throws Exception {
        String symbol = instrument();
        long buyer = customer(1_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));

        // Reserves the protective limit 105 * 10 = 1050, more than the 1000 spendable.
        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(market(buyer, symbol, Side.BUY, 10)));

        assertEquals(0, countOrders(buyer));
        assertEquals(0, account(buyer).reservedCash());
    }

    @Test
    void unknownAccountIsRejected() throws Exception {
        String symbol = instrument();

        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(limit(999_999, symbol, Side.BUY, 100, 10)));
    }

    @Test
    void nonCustomerAccountIsRejected() throws Exception {
        String symbol = instrument();
        long brokerAccount = broker.createAccount(AccountType.BROKER, "Broker");

        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(limit(brokerAccount, symbol, Side.BUY, 100, 10)));

        assertEquals(0, countOrders(brokerAccount));
    }

    @Test
    void unknownInstrumentIsRejected() throws Exception {
        long buyer = customer(100_000);

        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(limit(buyer, "NO-SUCH", Side.BUY, 100, 10)));

        assertEquals(0, countOrders(buyer));
        assertEquals(0, account(buyer).reservedCash());
    }

    @Test
    void haltedInstrumentIsRejected() throws Exception {
        String symbol = instrument();
        try (Connection conn = dataSource.getConnection()) {
            new InstrumentRepository().updateStatus(conn, symbol, InstrumentStatus.HALTED);
        }
        long buyer = customer(100_000);

        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10)));

        assertEquals(0, countOrders(buyer));
        assertEquals(0, account(buyer).reservedCash());
    }

    @Test
    void priceNotMultipleOfTickSizeIsRejected() throws Exception {
        String symbol = instrument(5, 1); // prices must be multiples of 5 öre
        long buyer = customer(100_000);

        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(limit(buyer, symbol, Side.BUY, 102, 10)));

        assertEquals(0, countOrders(buyer));
        assertEquals(0, account(buyer).reservedCash());
    }

    @Test
    void quantityNotMultipleOfLotSizeIsRejected() throws Exception {
        String symbol = instrument(1, 10); // quantities must be multiples of 10
        long buyer = customer(100_000);

        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 15)));

        assertEquals(0, countOrders(buyer));
        assertEquals(0, account(buyer).reservedCash());
    }

    @Test
    void buyNeedingMoreThanSpendableCashIsRejected() throws Exception {
        String symbol = instrument();
        long buyer = customer(1_000);
        // A resting order reserves 600, leaving 400 spendable.
        broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 6));

        // Needs 500: less than cash (1000) but more than spendable (400).
        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 5)));

        assertEquals(1, countOrders(buyer));
        assertEquals(600, account(buyer).reservedCash());
    }

    @Test
    void sellWithoutPositionIsRejected() throws Exception {
        String symbol = instrument();
        long seller = customer(0);

        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10)));

        assertEquals(0, countOrders(seller));
    }

    @Test
    void sellOfMoreThanSpendableSharesIsRejected() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 10, 1_000);
        // A resting order reserves 6 shares, leaving 4 spendable.
        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 6));

        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 5)));

        assertEquals(1, countOrders(seller));
        assertEquals(6, position(seller, symbol).reservedQuantity());
    }

    @Test
    void repeatedClientOrderIdIsRejectedAndReservesNothing() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        OrderRequest first = limit(buyer, symbol, Side.BUY, 100, 10);
        broker.placeOrder(first);

        // The UNIQUE constraint fails after cash was reserved, so the rollback must undo
        // the reservation too.
        OrderRequest repeat = new OrderRequest(buyer, first.clientOrderId(), symbol, Side.BUY,
                OrderType.LIMIT, 100L, 20);
        assertThrows(SQLException.class, () -> broker.placeOrder(repeat));

        assertEquals(1, countOrders(buyer));
        assertEquals(1_000, account(buyer).reservedCash());
    }

    // ---- Orders that rest in the book -------------------------------------------

    @Test
    void restingLimitBuyReservesPriceTimesQuantity() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);

        long orderId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 250, 10));

        OrderRow order = order(orderId);
        assertEquals(OrderStatus.NEW, order.status());
        assertEquals(10, order.remaining());
        Account account = account(buyer);
        assertEquals(100_000, account.cash()); // nothing has left the account
        assertEquals(2_500, account.reservedCash());
    }

    @Test
    void restingLimitSellReservesShares() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);

        long orderId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 30));

        assertEquals(OrderStatus.NEW, order(orderId).status());
        Position position = position(seller, symbol);
        assertEquals(100, position.quantity()); // nothing has left the account
        assertEquals(30, position.reservedQuantity());
    }

    // ---- Orders that trade ------------------------------------------------------

    @Test
    void matchingOrdersMoveCashAndSharesAndFillBothOrders() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000); // average cost 50 per share

        long sellId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        long buyId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        // Buyer paid 10 * 100 and got 10 shares at a cost of 1000.
        Account buyerAccount = account(buyer);
        assertEquals(99_000, buyerAccount.cash());
        assertEquals(0, buyerAccount.reservedCash());
        Position buyerPosition = position(buyer, symbol);
        assertEquals(10, buyerPosition.quantity());
        assertEquals(1_000, buyerPosition.costBasis());
        assertEquals(0, buyerPosition.reservedQuantity());

        // Seller received 1000 and gave up 10 shares and their share of the cost (500).
        Account sellerAccount = account(seller);
        assertEquals(1_000, sellerAccount.cash());
        assertEquals(0, sellerAccount.reservedCash());
        Position sellerPosition = position(seller, symbol);
        assertEquals(90, sellerPosition.quantity());
        assertEquals(4_500, sellerPosition.costBasis());
        assertEquals(0, sellerPosition.reservedQuantity());

        // Both orders filled.
        assertEquals(OrderStatus.FILLED, order(buyId).status());
        assertEquals(0, order(buyId).remaining());
        assertEquals(OrderStatus.FILLED, order(sellId).status());
        assertEquals(0, order(sellId).remaining());

        // One trades row, with both sides recorded.
        List<TradeRow> trades = trades(symbol);
        assertEquals(1, trades.size());
        assertEquals(new TradeRow(buyId, sellId, buyer, seller, 100, 10), trades.get(0));
    }

    @Test
    void tradeIsBookedInABalancedLedger() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);

        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        // Cash from buyer to seller, shares from seller to buyer.
        List<Entry> entries = tradeEntries(symbol);
        assertEquals(List.of(
                new Entry(buyer, "SEK", -1_000),
                new Entry(seller, "SEK", 1_000),
                new Entry(seller, symbol, -10),
                new Entry(buyer, symbol, 10)), entries);

        // Every asset sums to zero.
        Map<String, Long> sums = new HashMap<>();
        for (Entry entry : entries) {
            sums.merge(entry.asset(), entry.amount(), Long::sum);
        }
        assertEquals(Map.of("SEK", 0L, symbol, 0L), sums);
    }

    @Test
    void partlyFilledRestingSellKeepsSharesReservedForTheRest() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);

        long sellId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 4));

        OrderRow sell = order(sellId);
        assertEquals(OrderStatus.PARTIALLY_FILLED, sell.status());
        assertEquals(6, sell.remaining());
        Position sellerPosition = position(seller, symbol);
        assertEquals(96, sellerPosition.quantity());
        assertEquals(6, sellerPosition.reservedQuantity());
    }

    @Test
    void buyTradingBelowItsLimitReleasesTheDifference() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);

        broker.placeOrder(limit(seller, symbol, Side.SELL, 90, 10));
        // Reserves 10 * 100 = 1000, but trades at the resting price 90.
        broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        Account account = account(buyer);
        assertEquals(99_100, account.cash()); // paid 900
        assertEquals(0, account.reservedCash()); // the saved 100 is released too
        assertEquals(900, position(buyer, symbol).costBasis());
    }

    @Test
    void partlyFilledBuyRestsWithReservationForTheRest() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);

        broker.placeOrder(limit(seller, symbol, Side.SELL, 90, 4));
        long buyId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        OrderRow buy = order(buyId);
        assertEquals(OrderStatus.PARTIALLY_FILLED, buy.status());
        assertEquals(6, buy.remaining());
        Account account = account(buyer);
        assertEquals(99_640, account.cash()); // paid 4 * 90
        assertEquals(600, account.reservedCash()); // still needs 6 * 100
    }

    @Test
    void iocLeftoverIsCancelledAndItsReservationReleased() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);

        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 4));
        long buyId = broker.placeOrder(order(buyer, symbol, Side.BUY, OrderType.IOC, 100L, 10));

        OrderRow buy = order(buyId);
        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertEquals(6, buy.remaining());
        Account account = account(buyer);
        assertEquals(99_600, account.cash());
        assertEquals(0, account.reservedCash());
        assertEquals(4, position(buyer, symbol).quantity());
    }

    @Test
    void fokThatCannotFillCompletelyIsCancelledWithoutTrading() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);

        long sellId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 4));
        long buyId = broker.placeOrder(order(buyer, symbol, Side.BUY, OrderType.FOK, 100L, 10));

        OrderRow buy = order(buyId);
        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertEquals(10, buy.remaining());
        assertEquals(0, trades(symbol).size());
        Account account = account(buyer);
        assertEquals(100_000, account.cash());
        assertEquals(0, account.reservedCash());
        // The resting sell is untouched.
        assertEquals(OrderStatus.NEW, order(sellId).status());
        assertEquals(4, position(seller, symbol).reservedQuantity());
    }

    @Test
    void marketBuyTradesWithinFivePercentOfBestAskAndCancelsTheRest() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        long at100 = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 4));
        long at105 = broker.placeOrder(limit(seller, symbol, Side.SELL, 105, 4)); // exactly 5% above: inside
        broker.placeOrder(limit(seller, symbol, Side.SELL, 106, 4)); // more than 5% above: outside

        long buyId = broker.placeOrder(market(buyer, symbol, Side.BUY, 12));

        // Stored as the IOC it became, limited to 100 + 5%.
        OrderRow buy = order(buyId);
        assertEquals(OrderType.IOC, buy.orderType());
        assertEquals(105L, buy.price());
        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertEquals(4, buy.remaining());

        assertEquals(List.of(
                new TradeRow(buyId, at100, buyer, seller, 100, 4),
                new TradeRow(buyId, at105, buyer, seller, 105, 4)), trades(symbol));
        Account account = account(buyer);
        assertEquals(100_000 - 400 - 420, account.cash());
        assertEquals(0, account.reservedCash());
    }

    @Test
    void marketBuyLimitIsRoundedDownToTheTickSize() throws Exception {
        String symbol = instrument(5, 1); // prices must be multiples of 5 öre
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        broker.placeOrder(limit(seller, symbol, Side.SELL, 130, 1));

        // 5% of 130 is 6.5, so the band is 6 whole öre: 130 + 6 = 136, rounded down
        // to the tick 135.
        long buyId = broker.placeOrder(market(buyer, symbol, Side.BUY, 1));

        assertEquals(135L, order(buyId).price());
        assertEquals(OrderStatus.FILLED, order(buyId).status());
    }

    @Test
    void marketSellTradesWithinFivePercentOfBestBidAndCancelsTheRest() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        long at100 = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 4));
        long at95 = broker.placeOrder(limit(buyer, symbol, Side.BUY, 95, 4)); // exactly 5% below: inside
        broker.placeOrder(limit(buyer, symbol, Side.BUY, 94, 4)); // more than 5% below: outside

        long sellId = broker.placeOrder(market(seller, symbol, Side.SELL, 12));

        // Stored as the IOC it became, limited to 100 - 5%.
        OrderRow sell = order(sellId);
        assertEquals(OrderType.IOC, sell.orderType());
        assertEquals(95L, sell.price());
        assertEquals(OrderStatus.CANCELLED, sell.status());
        assertEquals(4, sell.remaining());

        assertEquals(List.of(
                new TradeRow(at100, sellId, buyer, seller, 100, 4),
                new TradeRow(at95, sellId, buyer, seller, 95, 4)), trades(symbol));
        assertEquals(400 + 380, account(seller).cash());
        Position sellerPosition = position(seller, symbol);
        assertEquals(92, sellerPosition.quantity());
        assertEquals(0, sellerPosition.reservedQuantity()); // the 4 not sold are released
    }

    @Test
    void marketSellLimitIsRoundedUpToTheTickSize() throws Exception {
        String symbol = instrument(5, 1); // prices must be multiples of 5 öre
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        broker.placeOrder(limit(buyer, symbol, Side.BUY, 130, 1));

        // 5% of 130 is 6.5, so the band is 6 whole öre: 130 - 6 = 124, rounded up to
        // the tick 125.
        long sellId = broker.placeOrder(market(seller, symbol, Side.SELL, 1));

        assertEquals(125L, order(sellId).price());
        assertEquals(OrderStatus.FILLED, order(sellId).status());
    }

    @Test
    void marketSellWithNoBidsIsRejected() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);

        assertThrows(IllegalArgumentException.class,
                () -> broker.placeOrder(market(seller, symbol, Side.SELL, 10)));

        assertEquals(0, countOrders(seller));
        assertEquals(0, position(seller, symbol).reservedQuantity());
    }

    @Test
    void orderMeetingTheAccountsOwnOrderIsCancelledAndReleased() throws Exception {
        String symbol = instrument();
        long trader = customer(100_000);
        giveShares(trader, symbol, 100, 5_000);

        long sellId = broker.placeOrder(limit(trader, symbol, Side.SELL, 100, 10));
        long buyId = broker.placeOrder(limit(trader, symbol, Side.BUY, 100, 10));

        // Self-trade prevention: the incoming buy is cancelled, nothing trades.
        assertEquals(OrderStatus.CANCELLED, order(buyId).status());
        assertEquals(0, trades(symbol).size());
        Account account = account(trader);
        assertEquals(100_000, account.cash());
        assertEquals(0, account.reservedCash());
        // The resting sell is untouched.
        assertEquals(OrderStatus.NEW, order(sellId).status());
        assertEquals(10, position(trader, symbol).reservedQuantity());
    }

    // ---- Cancelling orders ------------------------------------------------------

    @Test
    void cancellingARestingBuyReleasesItsCash() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long buyId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        broker.cancelOrder(buyer, buyId);

        OrderRow buy = order(buyId);
        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertEquals(10, buy.remaining());
        Account account = account(buyer);
        assertEquals(100_000, account.cash());
        assertEquals(0, account.reservedCash());
    }

    @Test
    void cancellingARestingSellReleasesItsShares() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        long sellId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 30));

        broker.cancelOrder(seller, sellId);

        assertEquals(OrderStatus.CANCELLED, order(sellId).status());
        Position position = position(seller, symbol);
        assertEquals(100, position.quantity());
        assertEquals(0, position.reservedQuantity());
    }

    @Test
    void cancellingAPartlyFilledOrderReleasesOnlyWhatIsLeft() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        long sellId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 4));

        broker.cancelOrder(seller, sellId);

        OrderRow sell = order(sellId);
        assertEquals(OrderStatus.CANCELLED, sell.status());
        assertEquals(6, sell.remaining());
        Position position = position(seller, symbol);
        assertEquals(96, position.quantity()); // the 4 sold stay sold
        assertEquals(0, position.reservedQuantity());
        assertEquals(400, account(seller).cash());
    }

    @Test
    void aCancelledOrderNoLongerTrades() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        long sellId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        broker.cancelOrder(seller, sellId);

        long buyId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        // The cancelled sell is gone from the book, so the buy rests instead.
        assertEquals(0, trades(symbol).size());
        assertEquals(OrderStatus.NEW, order(buyId).status());
    }

    @Test
    void cancellingAnotherAccountsOrderIsRejectedAndChangesNothing() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long stranger = customer(100_000);
        long buyId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> broker.cancelOrder(stranger, buyId));

        // Same message as for an order that does not exist.
        assertEquals("No order with id " + buyId, e.getMessage());
        assertEquals(OrderStatus.NEW, order(buyId).status());
        assertEquals(1_000, account(buyer).reservedCash());

        // Still in the book: a matching sell trades with it.
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        assertEquals(1, trades(symbol).size());
    }

    @Test
    void cancellingAnUnknownOrderIsRejected() throws Exception {
        long account = customer(0);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> broker.cancelOrder(account, 999_999));

        assertEquals("No order with id 999999", e.getMessage());
    }

    @Test
    void cancellingAFilledOrderIsRejected() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        long sellId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        assertThrows(IllegalArgumentException.class, () -> broker.cancelOrder(seller, sellId));

        assertEquals(OrderStatus.FILLED, order(sellId).status());
        assertEquals(1_000, account(seller).cash());
    }

    @Test
    void cancellingTwiceIsRejectedAndReleasesOnlyOnce() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long otherBuyId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 5)); // keeps 500 reserved
        long buyId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));
        broker.cancelOrder(buyer, buyId);

        assertThrows(IllegalArgumentException.class, () -> broker.cancelOrder(buyer, buyId));

        // Only the other order's reservation is left.
        assertEquals(500, account(buyer).reservedCash());
        assertEquals(OrderStatus.NEW, order(otherBuyId).status());
    }

    @Test
    void fillOfACancelledOrderKeepsItCancelled() throws Exception {
        // The race cancelOrder is built for: the engine trades part of an order, the
        // order is cancelled, and only then is the trade booked. Here the late
        // booking is played by calling fill() directly after the cancel.
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        long sellId = broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));
        broker.cancelOrder(seller, sellId);

        try (Connection conn = dataSource.getConnection()) {
            new OrderRepository().fill(conn, sellId, 4);
        }

        OrderRow sell = order(sellId);
        assertEquals(OrderStatus.CANCELLED, sell.status());
        assertEquals(6, sell.remaining());
    }

    // ---- Sequencing and the journal ---------------------------------------------

    @Test
    void restingOrderIsJournaledAndStoresItsSequence() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);

        long orderId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 250, 10));

        OrderRow order = order(orderId);
        JournalRecord.NewOrder record = (JournalRecord.NewOrder) journalRecord(order.sequence());
        assertEquals(orderId, record.orderId());
        assertEquals(buyer, record.accountId());
        assertEquals(order.clientOrderId(), record.clientOrderId());
        assertEquals(symbol, record.symbol());
        assertEquals(Side.BUY, record.side());
        assertEquals(OrderType.LIMIT, record.orderType());
        assertEquals(250, record.price());
        assertEquals(10, record.quantity());
        assertEquals(order.createdAt(), record.createdAt());
    }

    @Test
    void consecutiveOrdersGetConsecutiveSequences() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);

        long first = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));
        long second = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        assertEquals(order(first).sequence() + 1, order(second).sequence());
    }

    @Test
    void orderThatTradesStoresItsSequence() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        long buyer = customer(100_000);
        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));

        long buyId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        OrderRow buy = order(buyId);
        assertEquals(OrderStatus.FILLED, buy.status());
        assertEquals(buyId, ((JournalRecord.NewOrder) journalRecord(buy.sequence())).orderId());
    }

    @Test
    void marketOrderIsJournaledAsTheIocItBecame() throws Exception {
        String symbol = instrument();
        long seller = customer(0);
        giveShares(seller, symbol, 100, 5_000);
        long buyer = customer(100_000);
        broker.placeOrder(limit(seller, symbol, Side.SELL, 100, 10));

        long buyId = broker.placeOrder(market(buyer, symbol, Side.BUY, 10));

        JournalRecord.NewOrder record = (JournalRecord.NewOrder) journalRecord(order(buyId).sequence());
        assertEquals(OrderType.IOC, record.orderType());
        assertEquals(105, record.price());
    }

    @Test
    void cancelIsJournaled() throws Exception {
        String symbol = instrument();
        long buyer = customer(100_000);
        long buyId = broker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10));

        broker.cancelOrder(buyer, buyId);

        List<JournalRecord> records = JournalReader.readAll(journalPath);
        assertTrue(records.stream().anyMatch(r -> r instanceof JournalRecord.Cancel c
                && c.symbol().equals(symbol) && c.orderId() == buyId));
    }

    @Test
    void failedJournalWriteLeavesTheOrderStoredWithoutSequence() throws Exception {
        // Its own sequencer, so the shared one keeps working for the other tests.
        MatchingEngine engine = new MatchingEngine(1);
        JournalWriter brokenJournal = new JournalWriter(journalDir.resolve("broken.bin"));
        brokenJournal.close();
        Broker brokenBroker = new Broker(dataSource, new AccountRepository(), new LedgerRepository(),
                new InstrumentRepository(), new PositionRepository(), new OrderRepository(), new TradeRepository(),
                engine, new Sequencer(brokenJournal, engine, 1));
        String symbol = instrument();
        long buyer = customer(100_000);

        assertThrows(IOException.class,
                () -> brokenBroker.placeOrder(limit(buyer, symbol, Side.BUY, 100, 10)));

        // Reconcile at startup decides this order's fate from the journal.
        assertEquals(1, countOrders(buyer));
        OrderRow order = ordersOf(buyer).get(0);
        assertEquals(OrderStatus.NEW, order.status());
        assertNull(order.sequence());
        assertEquals(1_000, account(buyer).reservedCash());
        assertNull(engine.bestBid(symbol));
    }

    // ---- Helpers ----------------------------------------------------------------

    // A new instrument with a fresh symbol, so each test gets an empty order book.
    private static String instrument(long tickSize, long lotSize) throws SQLException {
        String symbol = "TEST-" + nextId++;
        try (Connection conn = dataSource.getConnection()) {
            new InstrumentRepository().insertInstrument(conn, symbol, "Test instrument", tickSize, lotSize);
        }
        return symbol;
    }

    private static String instrument() throws SQLException {
        return instrument(1, 1);
    }

    // A new CUSTOMER account, with cash deposited if cash > 0.
    private static long customer(long cash) throws SQLException {
        long id = broker.createAccount(AccountType.CUSTOMER, "Customer");
        if (cash > 0) {
            broker.deposit(id, cash, "test-deposit-" + nextId++);
        }
        return id;
    }

    // Gives the account shares to sell, the way they really arrive: a securities
    // transfer in, with a ledger transaction and a fresh Euroclear reference.
    private static void giveShares(long accountId, String symbol, long quantity, long cost) throws SQLException {
        broker.transferSecuritiesIn(accountId, symbol, quantity, cost, "test-transfer-" + nextId++);
    }

    private static OrderRequest order(long accountId, String symbol, Side side, OrderType type, Long price,
            long quantity) {
        return new OrderRequest(accountId, "client-" + nextId++, symbol, side, type, price, quantity);
    }

    private static OrderRequest limit(long accountId, String symbol, Side side, long price, long quantity) {
        return order(accountId, symbol, side, OrderType.LIMIT, price, quantity);
    }

    private static OrderRequest market(long accountId, String symbol, Side side, long quantity) {
        return order(accountId, symbol, side, OrderType.MARKET, null, quantity);
    }

    private static Account account(long accountId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new AccountRepository().findById(conn, accountId).orElseThrow();
        }
    }

    private static Position position(long accountId, String symbol) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new PositionRepository().findByAccountAndSymbol(conn, accountId, symbol).orElseThrow();
        }
    }

    private static OrderRow order(long orderId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return new OrderRepository().findById(conn, orderId).orElseThrow();
        }
    }

    // The journal record with the given sequence; sequences start at 1 with no gaps.
    private static JournalRecord journalRecord(long sequence) throws IOException {
        return JournalReader.readAll(journalPath).get((int) (sequence - 1));
    }

    private static List<OrderRow> ordersOf(long accountId) throws SQLException {
        List<OrderRow> orders = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(
                        "SELECT order_id FROM orders WHERE account_id = ? ORDER BY order_id")) {
            ps.setLong(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    orders.add(new OrderRepository().findById(conn, rs.getLong(1)).orElseThrow());
                }
            }
        }
        return orders;
    }

    private static long countOrders(long accountId) throws SQLException {
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM orders WHERE account_id = ?")) {
            ps.setLong(1, accountId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    // One trades row, as the tests compare it.
    private record TradeRow(long buyOrderId, long sellOrderId, long buyAccountId, long sellAccountId,
            long price, long quantity) {
    }

    private static List<TradeRow> trades(String symbol) throws SQLException {
        String sql = "SELECT buy_order_id, sell_order_id, buy_account_id, sell_account_id, price, quantity "
                + "FROM trades WHERE symbol = ? ORDER BY trade_id";
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, symbol);
            try (ResultSet rs = ps.executeQuery()) {
                List<TradeRow> trades = new ArrayList<>();
                while (rs.next()) {
                    trades.add(new TradeRow(rs.getLong("buy_order_id"), rs.getLong("sell_order_id"),
                            rs.getLong("buy_account_id"), rs.getLong("sell_account_id"),
                            rs.getLong("price"), rs.getLong("quantity")));
                }
                return trades;
            }
        }
    }

    // One ledger_entries row, as the tests compare it.
    private record Entry(long accountId, String asset, long amount) {
    }

    // The ledger entries of all TRADE transactions for trades in symbol, in the
    // order they were written.
    private static List<Entry> tradeEntries(String symbol) throws SQLException {
        String sql = "SELECT e.account_id, e.asset, e.amount FROM ledger_entries e "
                + "JOIN ledger_transactions lt ON lt.transaction_id = e.transaction_id "
                + "JOIN trades t ON t.trade_id = lt.trade_id "
                + "WHERE t.symbol = ? ORDER BY e.entry_id";
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, symbol);
            try (ResultSet rs = ps.executeQuery()) {
                List<Entry> entries = new ArrayList<>();
                while (rs.next()) {
                    entries.add(new Entry(rs.getLong("account_id"), rs.getString("asset"), rs.getLong("amount")));
                }
                return entries;
            }
        }
    }
}
