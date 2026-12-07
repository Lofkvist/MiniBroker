package se.lofkvist.minibroker.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

class OrderBookTest {

    // JUnit creates a fresh OrderBookTest object for every test, so each test starts
    // with its own empty book and order ids starting at 1.
    private final OrderBook book = new OrderBook("VOLV-B");
    private long nextId = 1;

    // ---- Helpers ----------------------------------------------------------------

    // A new order with the fields the tests care about; the rest is filled in.
    // The id doubles as the sequence number, so later orders are "younger".
    private Order order(long accountId, Side side, OrderType type, long price, long quantity) {
        long id = nextId++;
        return new Order(id, accountId, "c" + id, "VOLV-B", side, type, price, quantity, quantity, id,
                OrderStatus.NEW, Instant.EPOCH);
    }

    private Order limit(long accountId, Side side, long price, long quantity) {
        return order(accountId, side, OrderType.LIMIT, price, quantity);
    }

    private static void assertTrade(Trade trade, Order buy, Order sell, long price, long quantity) {
        assertEquals(buy.orderId(), trade.buyOrderId());
        assertEquals(sell.orderId(), trade.sellOrderId());
        assertEquals(price, trade.price());
        assertEquals(quantity, trade.quantity());
    }

    // ---- Basic matching ---------------------------------------------------------

    @Test
    void limitBuyExactlyMatchingAskFillsBoth() {
        Order ask = limit(1, Side.SELL, 25_000, 100);
        book.processOrder(ask);

        Order buy = limit(2, Side.BUY, 25_000, 100);
        List<Trade> trades = book.processOrder(buy);

        assertEquals(1, trades.size());
        assertTrade(trades.get(0), buy, ask, 25_000, 100);
        assertEquals(0, buy.remaining());
        assertEquals(0, ask.remaining());
        assertEquals(OrderStatus.FILLED, buy.status());
        assertEquals(OrderStatus.FILLED, ask.status());

        // The book is now empty: another buy finds nothing to trade with
        assertTrue(book.processOrder(limit(3, Side.BUY, 25_000, 1)).isEmpty());
    }

    @Test
    void limitBuyLargerThanAskFillsAndRestsTheRemainder() {
        Order ask = limit(1, Side.SELL, 25_000, 50);
        book.processOrder(ask);

        Order buy = limit(2, Side.BUY, 25_000, 80);
        List<Trade> trades = book.processOrder(buy);

        assertEquals(1, trades.size());
        assertTrade(trades.get(0), buy, ask, 25_000, 50);
        assertEquals(30, buy.remaining());
        assertEquals(OrderStatus.PARTIALLY_FILLED, buy.status());

        // The remaining 30 rest as a bid: a seller at 250 trades with it
        Order sell = limit(3, Side.SELL, 25_000, 30);
        List<Trade> later = book.processOrder(sell);
        assertEquals(1, later.size());
        assertTrade(later.get(0), buy, sell, 25_000, 30);
    }

    @Test
    void limitBuyWalksSeveralPriceLevels() {
        Order ask250 = limit(1, Side.SELL, 25_000, 50);
        Order ask251 = limit(2, Side.SELL, 25_100, 50);
        Order ask252 = limit(3, Side.SELL, 25_200, 200);
        book.processOrder(ask250);
        book.processOrder(ask251);
        book.processOrder(ask252);

        Order buy = limit(4, Side.BUY, 25_200, 120);
        List<Trade> trades = book.processOrder(buy);

        assertEquals(3, trades.size());
        assertTrade(trades.get(0), buy, ask250, 25_000, 50);
        assertTrade(trades.get(1), buy, ask251, 25_100, 50);
        assertTrade(trades.get(2), buy, ask252, 25_200, 20);
        assertEquals(0, buy.remaining());
        assertEquals(180, ask252.remaining());
    }

    @Test
    void tradeHappensAtTheRestingOrdersPrice() {
        Order ask = limit(1, Side.SELL, 25_000, 50);
        book.processOrder(ask);

        // The buyer is willing to pay 260, but the seller asked 250
        Order buy = limit(2, Side.BUY, 26_000, 50);
        List<Trade> trades = book.processOrder(buy);

        assertEquals(1, trades.size());
        assertEquals(25_000, trades.get(0).price());
    }

    @Test
    void noTradeWhenPricesDoNotCross() {
        Order bid = limit(1, Side.BUY, 24_900, 100);
        book.processOrder(bid);

        Order ask = limit(2, Side.SELL, 25_000, 100);
        List<Trade> trades = book.processOrder(ask);

        assertTrue(trades.isEmpty());
        assertEquals(100, bid.remaining());
        assertEquals(100, ask.remaining());
        assertEquals(OrderStatus.NEW, ask.status());
    }

    // ---- Priority ---------------------------------------------------------------

    @Test
    void cheapestAskIsFilledFirst() {
        Order expensive = limit(1, Side.SELL, 25_200, 50); // arrives first
        Order cheap = limit(2, Side.SELL, 25_000, 50); // arrives second, but is cheaper
        book.processOrder(expensive);
        book.processOrder(cheap);

        Order buy = limit(3, Side.BUY, 25_200, 50);
        List<Trade> trades = book.processOrder(buy);

        assertEquals(1, trades.size());
        assertTrade(trades.get(0), buy, cheap, 25_000, 50);
        assertEquals(50, expensive.remaining());
    }

    @Test
    void olderAskAtTheSamePriceIsFilledFirst() {
        Order older = limit(1, Side.SELL, 25_000, 50);
        Order newer = limit(2, Side.SELL, 25_000, 50);
        book.processOrder(older);
        book.processOrder(newer);

        Order buy = limit(3, Side.BUY, 25_000, 50);
        List<Trade> trades = book.processOrder(buy);

        assertEquals(1, trades.size());
        assertTrade(trades.get(0), buy, older, 25_000, 50);
        assertEquals(50, newer.remaining());
    }

    // ---- Order types ------------------------------------------------------------

    @Test
    void marketBuyTakesAnyPriceAndCancelsTheRest() {
        Order ask250 = limit(1, Side.SELL, 25_000, 50);
        Order ask300 = limit(2, Side.SELL, 30_000, 50);
        book.processOrder(ask250);
        book.processOrder(ask300);

        Order buy = order(3, Side.BUY, OrderType.MARKET, 0, 150); // price is ignored for MARKET
        List<Trade> trades = book.processOrder(buy);

        assertEquals(2, trades.size());
        assertTrade(trades.get(0), buy, ask250, 25_000, 50);
        assertTrade(trades.get(1), buy, ask300, 30_000, 50);
        assertEquals(50, buy.remaining());
        assertEquals(OrderStatus.CANCELLED, buy.status());

        // The leftover 50 did not rest: a seller finds no bid to trade with
        assertTrue(book.processOrder(limit(4, Side.SELL, 100, 10)).isEmpty());
    }

    @Test
    void iocFillsWhatItCanAndCancelsTheRest() {
        Order ask = limit(1, Side.SELL, 25_000, 50);
        book.processOrder(ask);

        Order buy = order(2, Side.BUY, OrderType.IOC, 25_000, 80);
        List<Trade> trades = book.processOrder(buy);

        assertEquals(1, trades.size());
        assertTrade(trades.get(0), buy, ask, 25_000, 50);
        assertEquals(30, buy.remaining());
        assertEquals(OrderStatus.CANCELLED, buy.status());

        // The leftover 30 did not rest
        assertTrue(book.processOrder(limit(3, Side.SELL, 25_000, 30)).isEmpty());
    }

    @Test
    void fokFillsCompletelyWhenEnoughIsAvailable() {
        Order ask250 = limit(1, Side.SELL, 25_000, 50);
        Order ask251 = limit(2, Side.SELL, 25_100, 50);
        book.processOrder(ask250);
        book.processOrder(ask251);

        Order buy = order(3, Side.BUY, OrderType.FOK, 25_100, 80);
        List<Trade> trades = book.processOrder(buy);

        assertEquals(2, trades.size());
        assertTrade(trades.get(0), buy, ask250, 25_000, 50);
        assertTrade(trades.get(1), buy, ask251, 25_100, 30);
        assertEquals(0, buy.remaining());
        assertEquals(OrderStatus.FILLED, buy.status());
    }

    @Test
    void fokIsCancelledWithoutTradesWhenNotEnoughIsAvailable() {
        Order ask250 = limit(1, Side.SELL, 25_000, 50);
        Order ask252 = limit(2, Side.SELL, 25_200, 50); // above the FOK's limit
        book.processOrder(ask250);
        book.processOrder(ask252);

        Order buy = order(3, Side.BUY, OrderType.FOK, 25_100, 80);
        List<Trade> trades = book.processOrder(buy);

        assertTrue(trades.isEmpty());
        assertEquals(80, buy.remaining());
        assertEquals(OrderStatus.CANCELLED, buy.status());
        // The book is untouched
        assertEquals(50, ask250.remaining());
        assertEquals(50, ask252.remaining());
    }

    // ---- The SELL side ----------------------------------------------------------

    @Test
    void limitSellLargerThanBidFillsAndRestsTheRemainder() {
        Order bid = limit(1, Side.BUY, 25_000, 50);
        book.processOrder(bid);

        Order sell = limit(2, Side.SELL, 25_000, 80);
        List<Trade> trades = book.processOrder(sell);

        assertEquals(1, trades.size());
        assertTrade(trades.get(0), bid, sell, 25_000, 50);
        assertEquals(30, sell.remaining());
        assertEquals(OrderStatus.PARTIALLY_FILLED, sell.status());

        // The remaining 30 rest as an ask: a buyer at 250 trades with it
        Order buy = limit(3, Side.BUY, 25_000, 30);
        List<Trade> later = book.processOrder(buy);
        assertEquals(1, later.size());
        assertTrade(later.get(0), buy, sell, 25_000, 30);
    }

    @Test
    void highestBidIsFilledFirst() {
        Order low = limit(1, Side.BUY, 24_800, 50); // arrives first
        Order high = limit(2, Side.BUY, 25_000, 50); // arrives second, but pays more
        book.processOrder(low);
        book.processOrder(high);

        Order sell = limit(3, Side.SELL, 24_800, 50);
        List<Trade> trades = book.processOrder(sell);

        assertEquals(1, trades.size());
        assertTrade(trades.get(0), high, sell, 25_000, 50);
        assertEquals(50, low.remaining());
    }

    @Test
    void marketSellWalksBidsDownwardAndCancelsTheRest() {
        Order bid250 = limit(1, Side.BUY, 25_000, 50);
        Order bid200 = limit(2, Side.BUY, 20_000, 50);
        book.processOrder(bid250);
        book.processOrder(bid200);

        Order sell = order(3, Side.SELL, OrderType.MARKET, 0, 150);
        List<Trade> trades = book.processOrder(sell);

        assertEquals(2, trades.size());
        assertTrade(trades.get(0), bid250, sell, 25_000, 50);
        assertTrade(trades.get(1), bid200, sell, 20_000, 50);
        assertEquals(50, sell.remaining());
        assertEquals(OrderStatus.CANCELLED, sell.status());
    }

    @Test
    void fokSellIsCancelledWithoutTradesWhenNotEnoughIsAvailable() {
        Order bid = limit(1, Side.BUY, 25_000, 50);
        book.processOrder(bid);

        Order sell = order(2, Side.SELL, OrderType.FOK, 25_000, 80);
        List<Trade> trades = book.processOrder(sell);

        assertTrue(trades.isEmpty());
        assertEquals(OrderStatus.CANCELLED, sell.status());
        assertEquals(50, bid.remaining());
    }

    // ---- Cancel -----------------------------------------------------------------

    @Test
    void cancelRemovesARestingOrderFromTheBook() {
        Order bid = limit(1, Side.BUY, 25_000, 100);
        book.processOrder(bid);

        assertTrue(book.cancel(bid.orderId()).isPresent());

        assertEquals(OrderStatus.CANCELLED, bid.status());
        assertEquals(0, book.quantityAt(Side.BUY, 25_000));
        assertNull(book.bestBid());
        // A seller now finds nothing to trade with
        assertTrue(book.processOrder(limit(2, Side.SELL, 25_000, 100)).isEmpty());
    }

    @Test
    void cancelLeavesOtherOrdersAtTheSamePriceInPlace() {
        Order first = limit(1, Side.BUY, 25_000, 100);
        Order second = limit(2, Side.BUY, 25_000, 40);
        book.processOrder(first);
        book.processOrder(second);

        assertTrue(book.cancel(first.orderId()).isPresent());

        assertEquals(40, book.quantityAt(Side.BUY, 25_000));
        assertEquals(25_000L, book.bestBid());
        // The remaining order still trades
        Order sell = limit(3, Side.SELL, 25_000, 40);
        List<Trade> trades = book.processOrder(sell);
        assertEquals(1, trades.size());
        assertTrade(trades.get(0), second, sell, 25_000, 40);
    }

    @Test
    void cancelAPartiallyFilledOrderKeepsWhatWasFilled() {
        Order bid = limit(1, Side.BUY, 25_000, 100);
        book.processOrder(bid);
        book.processOrder(limit(2, Side.SELL, 25_000, 40));

        assertTrue(book.cancel(bid.orderId()).isPresent());

        assertEquals(60, bid.remaining()); // the unfilled part, for the broker to release
        assertEquals(OrderStatus.CANCELLED, bid.status());
        assertNull(book.bestBid());
    }

    @Test
    void cancelUnknownOrderReturnsFalse() {
        assertFalse(book.cancel(999).isPresent());
    }

    @Test
    void cancelTwiceReturnsFalseTheSecondTime() {
        Order bid = limit(1, Side.BUY, 25_000, 100);
        book.processOrder(bid);

        assertTrue(book.cancel(bid.orderId()).isPresent());
        assertFalse(book.cancel(bid.orderId()).isPresent());
    }

    @Test
    void cancelAFilledOrderReturnsFalseAndKeepsItFilled() {
        Order ask = limit(1, Side.SELL, 25_000, 50);
        book.processOrder(ask);
        book.processOrder(limit(2, Side.BUY, 25_000, 50));

        assertFalse(book.cancel(ask.orderId()).isPresent());
        assertEquals(OrderStatus.FILLED, ask.status());
    }

    // ---- Self-trade prevention --------------------------------------------------

    @Test
    void orderCrossingOwnRestingOrderIsCancelledWithoutTrading() {
        Order ownBid = limit(1, Side.BUY, 25_000, 100);
        book.processOrder(ownBid);

        Order ownSell = limit(1, Side.SELL, 24_900, 50); // same account, crosses its own bid
        List<Trade> trades = book.processOrder(ownSell);

        assertTrue(trades.isEmpty());
        assertEquals(OrderStatus.CANCELLED, ownSell.status());
        // The LIMIT leftover did not rest: no ask, so the book is not crossed
        assertNull(book.bestAsk());
        // The resting bid is untouched
        assertEquals(100, ownBid.remaining());
        assertEquals(OrderStatus.NEW, ownBid.status());
    }

    @Test
    void tradesWithOthersBeforeReachingOwnOrderStillHappen() {
        Order othersAsk = limit(2, Side.SELL, 25_000, 30); // older: first in line
        Order ownAsk = limit(1, Side.SELL, 25_000, 50); // newer: behind it
        book.processOrder(othersAsk);
        book.processOrder(ownAsk);

        Order buy = limit(1, Side.BUY, 25_000, 80);
        List<Trade> trades = book.processOrder(buy);

        // Trades 30 with the other account, then stops at its own order
        assertEquals(1, trades.size());
        assertTrade(trades.get(0), buy, othersAsk, 25_000, 30);
        assertEquals(50, buy.remaining());
        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertNull(book.bestBid()); // the leftover 50 did not rest
        assertEquals(50, ownAsk.remaining()); // own order untouched
    }

    @Test
    void opposingOrdersThatDoNotCrossCanBothRest() {
        Order ownBid = limit(1, Side.BUY, 24_900, 100);
        Order ownAsk = limit(1, Side.SELL, 25_100, 100);

        assertTrue(book.processOrder(ownBid).isEmpty());
        assertTrue(book.processOrder(ownAsk).isEmpty());

        // Both are in the book, like a market maker's quotes
        assertEquals(24_900L, book.bestBid());
        assertEquals(25_100L, book.bestAsk());
        assertEquals(OrderStatus.NEW, ownBid.status());
        assertEquals(OrderStatus.NEW, ownAsk.status());
    }

    @Test
    void fokStoppedByOwnOrderIsCancelledEvenIfOthersHaveEnoughBehindIt() {
        Order ownAsk = limit(1, Side.SELL, 25_000, 50); // first in line
        Order othersAsk = limit(2, Side.SELL, 25_000, 50); // enough, but behind the own order
        book.processOrder(ownAsk);
        book.processOrder(othersAsk);

        Order buy = order(1, Side.BUY, OrderType.FOK, 25_000, 50);
        List<Trade> trades = book.processOrder(buy);

        assertTrue(trades.isEmpty());
        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertEquals(50, ownAsk.remaining());
        assertEquals(50, othersAsk.remaining());
    }

    @Test
    void marketOrderReachingOwnOrderIsCancelled() {
        Order ownAsk = limit(1, Side.SELL, 25_000, 50);
        book.processOrder(ownAsk);

        Order buy = order(1, Side.BUY, OrderType.MARKET, 0, 50);
        List<Trade> trades = book.processOrder(buy);

        assertTrue(trades.isEmpty());
        assertEquals(OrderStatus.CANCELLED, buy.status());
        assertEquals(50, ownAsk.remaining());
    }

    // ---- Your first test --------------------------------------------------------

    @Test
    void limitBuysWithNoAsksMakeNoTrades() {
        // 1. Set up: create a book and put orders in it
        OrderBook book = new OrderBook("VOLV-B");
        Order ord1 = new Order(0,
                0,
                "c0",
                "VOLV-B",
                Side.BUY,
                OrderType.LIMIT,
                25000,
                100,
                100,
                0,
                OrderStatus.NEW,
                Instant.now());
        Order ord2 = new Order(1,
                0,
                "c1",
                "VOLV-B",
                Side.BUY,
                OrderType.LIMIT,
                24900,
                100,
                100,
                1,
                OrderStatus.NEW,
                Instant.now());

        // 2. Act: send both to the book. There are no sellers, so nothing can match.
        List<Trade> trades1 = book.processOrder(ord1);
        List<Trade> trades2 = book.processOrder(ord2);

        // 3. Check: no trades...
        assertTrue(trades1.isEmpty());
        assertTrue(trades2.isEmpty());

        // ...nothing was filled...
        assertEquals(100, ord1.remaining());
        assertEquals(100, ord2.remaining());

        // ...and nothing was cancelled: both are still NEW, resting in the book
        assertEquals(OrderStatus.NEW, ord1.status());
        assertEquals(OrderStatus.NEW, ord2.status());
    }
}