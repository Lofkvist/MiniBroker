package se.lofkvist.minibroker.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

// The bids and asks for one symbol. Not thread-safe: MatchingEngine serializes access.
public class OrderBook {

    private final String symbol;
    // price -> resting orders at that price, oldest first
    private final TreeMap<Long, ArrayDeque<Order>> bids = new TreeMap<>(Collections.reverseOrder());
    private final TreeMap<Long, ArrayDeque<Order>> asks = new TreeMap<>();

    // Must contain exactly the orders resting in bids and asks.
    private final Map<Long, Order> ordersById = new HashMap<>();

    // Assigned by the engine rather than the database, so replay reproduces the same ids.
    private final LongSupplier tradeIds;

    // The open quantity per price level, best price first on both sides.
    public record BookSnapshot(String symbol, List<PriceLevel> bids, List<PriceLevel> asks) {
    }

    // quantity is the sum of the remaining quantity of the orders resting at price.
    public record PriceLevel(long price, long quantity) {
    }

    public OrderBook(String symbol, LongSupplier tradeIds) {
        this.symbol = symbol;
        this.tradeIds = tradeIds;
    }

    // Stand-alone book with its own trade ids starting at 1.
    public OrderBook(String symbol) {
        this(symbol, new AtomicLong(1)::getAndIncrement);
    }

    private String symbol() {
        return this.symbol;
    }

    // Null if there are no bids.
    public Long bestBid() {
        return bids.isEmpty() ? null : bids.firstKey();
    }

    // Null if there are no asks.
    public Long bestAsk() {
        return asks.isEmpty() ? null : asks.firstKey();
    }

    public long quantityAt(Side side, long price) {
        ArrayDeque<Order> queue = (side == Side.BUY ? bids : asks).get(price);
        if (queue == null) {
            return 0;
        }
        long total = 0;
        for (Order order : queue) {
            total += order.remaining();
        }
        return total;
    }

    // Rejects an order the book cannot take, without changing the book. The broker never
    // sends one; checking anyway keeps a bug there from corrupting the book.
    public void validate(Order order) {
        if (!order.symbol().equals(symbol)) {
            throw new IllegalArgumentException("Order " + order.orderId() + " is for " + order.symbol()
                    + ", not " + symbol);
        }
        if (order.quantity() <= 0) {
            throw new IllegalArgumentException("Quantity must be positive, was " + order.quantity());
        }
        if (order.remaining() != order.quantity() || order.status() != OrderStatus.NEW) {
            throw new IllegalArgumentException("Order " + order.orderId() + " must be NEW and unfilled, was "
                    + order.status() + " with " + order.remaining() + " of " + order.quantity() + " remaining");
        }
        if (order.orderType() != OrderType.MARKET && order.price() <= 0) {
            throw new IllegalArgumentException("Price must be positive, was " + order.price());
        }
        if (ordersById.containsKey(order.orderId())) {
            throw new IllegalArgumentException("Order " + order.orderId() + " is already in the book");
        }
    }

    public List<Trade> processOrder(Order order) {
        validate(order);
        if (order.orderType() == OrderType.FOK) {
            if (!canFillCompletely(order)) {
                order.cancel();
                return List.of();
            }
        }

        List<Trade> trades = match(order);

        // Stopped by self-trade prevention: the remainder must not rest, or it would
        // cross the account's own order.
        if (order.status() == OrderStatus.CANCELLED) {
            return trades;
        }

        if (order.remaining() > 0 && order.orderType() == OrderType.LIMIT) {
            if (order.side() == Side.BUY) {
                bids.computeIfAbsent(order.price(), p -> new ArrayDeque<>()).addLast(order);
            } else {
                asks.computeIfAbsent(order.price(), p -> new ArrayDeque<>()).addLast(order);
            }
            ordersById.put(order.orderId(), order);
        } else if (order.remaining() > 0) {
            order.cancel();
        }

        return trades;
    }

    // Whether the whole order can be filled now within its limit. Does not change the book.
    private boolean canFillCompletely(Order order) {
        TreeMap<Long, ArrayDeque<Order>> opposite = (order.side() == Side.BUY) ? asks : bids;

        long available = 0;
        for (Map.Entry<Long, ArrayDeque<Order>> level : opposite.entrySet()) {
            long levelPrice = level.getKey();

            if (order.side() == Side.BUY && levelPrice > order.price()) {
                break;
            } else if (order.side() == Side.SELL && levelPrice < order.price()) {
                break;
            }

            for (Order resting : level.getValue()) {
                // Matching would stop here on self-trade prevention.
                if (resting.accountId() == order.accountId()) {
                    return false;
                }
                available += resting.remaining();
                if (available >= order.quantity()) {
                    return true;
                }
            }
        }
        return false;
    }

    // Price-time priority: best price first, oldest order first within a price.
    private List<Trade> match(Order incoming) {
        TreeMap<Long, ArrayDeque<Order>> opposite = (incoming.side() == Side.BUY) ? asks : bids;
        List<Trade> trades = new ArrayList<>();

        while (incoming.remaining() > 0) {
            Map.Entry<Long, ArrayDeque<Order>> best = opposite.firstEntry();
            if (best == null) {
                break;
            }
            long levelPrice = best.getKey();

            if (incoming.orderType() != OrderType.MARKET) {
                if (incoming.side() == Side.BUY && levelPrice > incoming.price()) {
                    break;
                } else if (incoming.side() == Side.SELL && levelPrice < incoming.price()) {
                    break;
                }
            }

            ArrayDeque<Order> queue = best.getValue();
            Order resting = queue.peekFirst();

            // Self-trade prevention: cancel the rest of the incoming order.
            if (resting.accountId() == incoming.accountId()) {
                incoming.cancel();
                break;
            }

            long qty = Math.min(incoming.remaining(), resting.remaining());

            Order buy = (incoming.side() == Side.BUY) ? incoming : resting;
            Order sell = (incoming.side() == Side.BUY) ? resting : incoming;
            trades.add(new Trade(tradeIds.getAsLong(), buy.orderId(), sell.orderId(),
                    buy.accountId(), sell.accountId(), symbol, levelPrice, qty, incoming.createdAt()));

            incoming.fill(qty);
            resting.fill(qty);

            if (resting.remaining() == 0) {
                queue.pollFirst();
                ordersById.remove(resting.orderId());

                if (queue.isEmpty()) {
                    opposite.remove(levelPrice);
                }
            }
        }
        return trades;
    }

    // Returns the cancelled quantity, or empty if the order is not resting.
    public OptionalLong cancel(long orderId) {
        Order order = ordersById.get(orderId);
        if (order == null) {
            return OptionalLong.empty();
        }

        long price = order.price();
        Side side = order.side();

        ArrayDeque<Order> queue = (side == Side.BUY ? bids : asks).get(price);
        queue.remove(order);

        if (queue.isEmpty()) {
            (side == Side.BUY ? bids : asks).remove(price);
        }

        ordersById.remove(orderId);
        order.cancel();

        return OptionalLong.of(order.remaining());
    }

    // A copy: later matching does not change it.
    public BookSnapshot snapshot() {
        return new BookSnapshot(symbol(), levels(bids), levels(asks));
    }

    private static List<PriceLevel> levels(TreeMap<Long, ArrayDeque<Order>> side) {
        List<PriceLevel> levels = new ArrayList<>();
        for (Map.Entry<Long, ArrayDeque<Order>> level : side.entrySet()) {
            long quantity = 0;
            for (Order order : level.getValue()) {
                quantity += order.remaining();
            }
            levels.add(new PriceLevel(level.getKey(), quantity));
        }
        return levels;
    }
}
