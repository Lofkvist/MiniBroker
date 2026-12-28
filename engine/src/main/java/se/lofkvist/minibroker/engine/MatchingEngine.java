package se.lofkvist.minibroker.engine;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;

import se.lofkvist.minibroker.engine.OrderBook.BookSnapshot;

// One order book per symbol, sharing one trade id counter so trade ids are unique
// across symbols. Synchronized because OrderBook is not thread-safe.
public class MatchingEngine {

    private final Map<String, OrderBook> books = new HashMap<>();
    // Starts at 1 on every start: Replay redoes every trade since the first, so the
    // replayed trades get their original ids and reconcile can recognise them.
    private final AtomicLong nextTradeId = new AtomicLong(1);

    // Throws IllegalArgumentException if processOrder would reject the order. Changes nothing.
    public synchronized void validate(Order order) {
        OrderBook book = books.get(order.symbol());
        (book == null ? new OrderBook(order.symbol()) : book).validate(order);
    }

    // Updates the order's remaining and status; a LIMIT remainder rests in the book.
    // Throws IllegalArgumentException, before changing anything, for an order validate rejects.
    public synchronized List<Trade> processOrder(Order order) {
        OrderBook book = books.computeIfAbsent(order.symbol(),
                symbol -> new OrderBook(symbol, nextTradeId::getAndIncrement));
        return book.processOrder(order);
    }

    // Null if there are no asks.
    public synchronized Long bestAsk(String symbol) {
        OrderBook book = books.get(symbol);
        return book == null ? null : book.bestAsk();
    }

    // Null if there are no bids.
    public synchronized Long bestBid(String symbol) {
        OrderBook book = books.get(symbol);
        return book == null ? null : book.bestBid();
    }

    // Returns the engine's remaining quantity, which can be lower than the database's
    // while trades are still being booked. Empty if the order is not resting.
    public synchronized OptionalLong cancel(String symbol, long orderId) {
        OrderBook book = books.get(symbol);
        return book == null ? OptionalLong.empty() : book.cancel(orderId);
    }

    // Empty lists if the symbol has no orders yet.
    public synchronized BookSnapshot snapshot(String symbol) {
        OrderBook book = books.get(symbol);
        return book == null ? new BookSnapshot(symbol, List.of(), List.of()) : book.snapshot();
    }
}
