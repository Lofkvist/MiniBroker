package se.lofkvist.minibroker.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

// Tests for MatchingEngine: routing orders to their symbol's book and the shared
// trade id counter. The matching rules themselves are tested in OrderBookTest.
class MatchingEngineTest {

    private final MatchingEngine engine = new MatchingEngine(1);
    private long nextId = 1;

    private Order limit(long accountId, String symbol, Side side, long price, long quantity) {
        long id = nextId++;
        return new Order(id, accountId, "c" + id, symbol, side, OrderType.LIMIT, price, quantity, quantity, id,
                OrderStatus.NEW, Instant.EPOCH);
    }

    @Test
    void tradeIdsAreUniqueAcrossSymbols() {
        engine.processOrder(limit(1, "VOLV-B", Side.SELL, 100, 1));
        List<Trade> volvo = engine.processOrder(limit(2, "VOLV-B", Side.BUY, 100, 1));
        engine.processOrder(limit(1, "ERIC-B", Side.SELL, 100, 1));
        List<Trade> ericsson = engine.processOrder(limit(2, "ERIC-B", Side.BUY, 100, 1));

        assertEquals(1, volvo.get(0).tradeId());
        assertEquals(2, ericsson.get(0).tradeId());
    }

    @Test
    void tradeIdsStartAtFirstTradeId() {
        MatchingEngine restarted = new MatchingEngine(500);

        restarted.processOrder(limit(1, "VOLV-B", Side.SELL, 100, 1));
        List<Trade> trades = restarted.processOrder(limit(2, "VOLV-B", Side.BUY, 100, 1));

        assertEquals(500, trades.get(0).tradeId());
    }

    @Test
    void ordersInDifferentSymbolsNeverMatch() {
        engine.processOrder(limit(1, "VOLV-B", Side.SELL, 100, 1));

        List<Trade> trades = engine.processOrder(limit(2, "ERIC-B", Side.BUY, 100, 1));

        assertTrue(trades.isEmpty());
    }

    @Test
    void bestAskAndBestBidComeFromTheSymbolsBook() {
        engine.processOrder(limit(1, "VOLV-B", Side.SELL, 105, 1));
        engine.processOrder(limit(1, "VOLV-B", Side.SELL, 103, 1));
        engine.processOrder(limit(2, "VOLV-B", Side.BUY, 98, 1));
        engine.processOrder(limit(2, "ERIC-B", Side.SELL, 50, 1));

        assertEquals(103L, engine.bestAsk("VOLV-B"));
        assertEquals(98L, engine.bestBid("VOLV-B"));
        assertEquals(50L, engine.bestAsk("ERIC-B"));
        assertNull(engine.bestBid("ERIC-B"));
    }

    @Test
    void bestAskAndBestBidAreNullForSymbolWithoutBook() {
        assertNull(engine.bestAsk("NO-SUCH"));
        assertNull(engine.bestBid("NO-SUCH"));
    }

    @Test
    void cancelRemovesARestingOrderFromItsBook() {
        Order resting = limit(1, "VOLV-B", Side.SELL, 100, 1);
        engine.processOrder(resting);

        assertTrue(engine.cancel("VOLV-B", resting.orderId()).isPresent());
        assertEquals(OrderStatus.CANCELLED, resting.status());

        // Nothing left to trade with.
        assertTrue(engine.processOrder(limit(2, "VOLV-B", Side.BUY, 100, 1)).isEmpty());
    }

    @Test
    void cancelReturnsWhatWasLeftOfAPartlyFilledOrder() {
        Order resting = limit(1, "VOLV-B", Side.SELL, 100, 10);
        engine.processOrder(resting);
        engine.processOrder(limit(2, "VOLV-B", Side.BUY, 100, 4));

        assertEquals(6, engine.cancel("VOLV-B", resting.orderId()).getAsLong());
    }

    @Test
    void cancelReturnsFalseForSymbolWithoutBook() {
        assertFalse(engine.cancel("NO-SUCH", 1).isPresent());
    }

    @Test
    void cancelReturnsFalseForOrderInAnotherSymbol() {
        Order resting = limit(1, "VOLV-B", Side.SELL, 100, 1);
        engine.processOrder(resting);
        engine.processOrder(limit(1, "ERIC-B", Side.SELL, 100, 1)); // ERIC-B gets a book

        assertFalse(engine.cancel("ERIC-B", resting.orderId()).isPresent());
        assertEquals(OrderStatus.NEW, resting.status());
    }
}
