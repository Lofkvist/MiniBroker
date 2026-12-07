package se.lofkvist.minibroker.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.TreeMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

public class OrderBook {

    private final String symbol;
    // price -> queue of orders at that price
    private final TreeMap<Long, ArrayDeque<Order>> bids = new TreeMap<>(Collections.reverseOrder()); // highest first
    private final TreeMap<Long, ArrayDeque<Order>> asks = new TreeMap<>(); // lowest first

    // Index: order id -> resting order, so cancel can find an order without
    // searching
    // every price level. Must always contain exactly the orders resting in bids and
    // asks.
    private final Map<Long, Order> ordersById = new HashMap<>();

    // Where trade ids come from. The engine assigns them (not the database), so
    // replaying the same orders gives the same ids. Books of different symbols share
    // one source through MatchingEngine, so ids never collide.
    private final LongSupplier tradeIds;

    // A book that hands out trade ids from tradeIds.
    public OrderBook(String symbol, LongSupplier tradeIds) {
        this.symbol = symbol;
        this.tradeIds = tradeIds;
    }

    // A stand-alone book with its own trade ids 1, 2, 3, ... (used by tests).
    public OrderBook(String symbol) {
        this(symbol, new AtomicLong(1)::getAndIncrement);
    }

    // ---- Read-only views of the book ----

    // The best (highest) bid price, or null if there are no bids.
    public Long bestBid() {
        return bids.isEmpty() ? null : bids.firstKey();
    }

    // The best (lowest) ask price, or null if there are no asks.
    public Long bestAsk() {
        return asks.isEmpty() ? null : asks.firstKey();
    }

    // Total remaining quantity waiting at one price on one side (0 if none).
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

    public List<Trade> processOrder(Order order) {
        // FOK: check first. If the whole quantity can't be filled, cancel and stop
        if (order.orderType() == OrderType.FOK) {
            if (!canFillCompletely(order)) {
                order.cancel();
                return List.of(); // no trades
            }
        }

        // Match as much as possible
        List<Trade> trades = match(order);

        // Stopped by self-trade prevention: the leftover must not rest, even for LIMIT,
        // or it would cross the account's own resting order.
        if (order.status() == OrderStatus.CANCELLED) {
            return trades;
        }

        // Leftover: LIMIT → into the book, the others → cancelled
        if (order.remaining() > 0 && order.orderType() == OrderType.LIMIT) {
            // Orders remaining and LIMIT order → into the book
            if (order.side() == Side.BUY) {
                bids.computeIfAbsent(order.price(), p -> new ArrayDeque<>()).addLast(order);
            } else {
                asks.computeIfAbsent(order.price(), p -> new ArrayDeque<>()).addLast(order);
            }

            // Order is in book, add to ordersById
            ordersById.put(order.orderId(), order);
        } else if (order.remaining() > 0) {
            order.cancel();
        }

        return trades;
    }

    // FOK check: can the whole order be filled right now, at acceptable prices?
    // Only reads the book, changes nothing.
    private boolean canFillCompletely(Order order) {
        // The side to look at: a BUY matches against the asks, a SELL against the bids
        TreeMap<Long, ArrayDeque<Order>> opposite = (order.side() == Side.BUY) ? asks : bids;

        long available = 0;
        for (Map.Entry<Long, ArrayDeque<Order>> level : opposite.entrySet()) {
            long levelPrice = level.getKey();

            // If this price is worse than the order's limit, stop looking
            if (order.side() == Side.BUY && levelPrice > order.price()) {
                break;
            } else if (order.side() == Side.SELL && levelPrice < order.price()) {
                break;
            }

            for (Order resting : level.getValue()) {
                // Matching would stop at the account's own order (self-trade prevention),
                // so nothing beyond it counts. We haven't reached the quantity yet.
                if (resting.accountId() == order.accountId()) {
                    return false;
                }

                // Add the resting order's remaining quantity to available
                available += resting.remaining();

                // If available has reached the order's quantity, it can be filled
                if (available >= order.quantity()) {
                    return true;
                }
            }

        }
        return false;
    }

    // Matches the incoming order against the opposite side: best price first, and
    // oldest order first within a price. Changes the book, and returns the trades.
    private List<Trade> match(Order incoming) {
        TreeMap<Long, ArrayDeque<Order>> opposite = (incoming.side() == Side.BUY) ? asks : bids;
        List<Trade> trades = new ArrayList<>();

        while (incoming.remaining() > 0) {
            // The best price level right now (null if the other side is empty)
            Map.Entry<Long, ArrayDeque<Order>> best = opposite.firstEntry();
            if (best == null) {
                break;
            }
            long levelPrice = best.getKey();

            // Stop at a price worse than the order's limit (MARKET orders have no limit)
            if (incoming.orderType() != OrderType.MARKET) {
                if (incoming.side() == Side.BUY && levelPrice > incoming.price()) {
                    break;
                } else if (incoming.side() == Side.SELL && levelPrice < incoming.price()) {
                    break;
                }
            }

            // Trade with the oldest order at this price
            ArrayDeque<Order> queue = best.getValue();
            Order resting = queue.peekFirst();

            // Self-trade prevention: an account never trades with itself.
            // Cancel what's left of the incoming order and stop matching.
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

            // Remove the resting order once it's used up, and the price level once it's
            // empty
            if (resting.remaining() == 0) {
                queue.pollFirst();
                // Order left the book, remove from index
                ordersById.remove(resting.orderId());

                if (queue.isEmpty()) {
                    opposite.remove(levelPrice);
                }
            }
        }
        return trades;
    }

    // Cancels a resting order and returns the quantity it still had left, i.e. what
    // was cancelled. Empty if it isn't in the book (already filled, already
    // cancelled, or unknown).
    public OptionalLong cancel(long orderId) {
        Order ord = ordersById.get(orderId);

        if (ord == null) {
            // Order not in index map
            return OptionalLong.empty();
        }

        long price = ord.price();
        Side side = ord.side();

        // Get its side and price and remove it
        ArrayDeque<Order> queue = (side == Side.BUY ? bids : asks).get(price);
        queue.remove(ord);

        if (queue.isEmpty()) {
            (side == Side.BUY ? bids : asks).remove(price);
        }

        // Remove from ordersById, call cancel() on the order
        ordersById.remove(orderId);
        ord.cancel();

        return OptionalLong.of(ord.remaining());
    }
}
