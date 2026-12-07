package se.lofkvist.minibroker.engine;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;

// The matching engine: one order book per symbol, all sharing one trade id counter,
// so trade ids are unique across symbols (trades.trade_id is the primary key).
//
// The methods are synchronized: only one thread at a time can be inside them, because
// OrderBook is not safe to use from several threads at once. The sequencer (roadmap
// step 4) will later feed orders in one at a time instead.
public class MatchingEngine {

    // symbol -> that symbol's book, created when the symbol gets its first order
    private final Map<String, OrderBook> books = new HashMap<>();

    // The next trade id to hand out, shared by all books.
    private final AtomicLong nextTradeId;

    // firstTradeId: 1 for an empty database. After a restart, one past the highest
    // trade_id already stored, until replay (step 4) rebuilds the books instead.
    public MatchingEngine(long firstTradeId) {
        this.nextTradeId = new AtomicLong(firstTradeId);
    }

    // Matches the order in its symbol's book and returns the trades it produced.
    // Changes the order itself: remaining and status; a LIMIT remainder rests in the book.
    public synchronized List<Trade> processOrder(Order order) {
        OrderBook book = books.computeIfAbsent(order.symbol(),
                symbol -> new OrderBook(symbol, nextTradeId::getAndIncrement));
        return book.processOrder(order);
    }

    // The best (lowest) ask price in symbol's book, or null if there are no asks.
    public synchronized Long bestAsk(String symbol) {
        OrderBook book = books.get(symbol);
        return book == null ? null : book.bestAsk();
    }

    // The best (highest) bid price in symbol's book, or null if there are no bids.
    public synchronized Long bestBid(String symbol) {
        OrderBook book = books.get(symbol);
        return book == null ? null : book.bestBid();
    }

    // Cancels a resting order and returns the quantity it still had left: the engine's
    // own number, which can be lower than the database's while trades are still being
    // booked. Empty if the symbol has no book or the order is not resting in it
    // (already filled, cancelled, or never rested).
    public synchronized OptionalLong cancel(String symbol, long orderId) {
        OrderBook book = books.get(symbol);
        return book == null ? OptionalLong.empty() : book.cancel(orderId);
    }
}
