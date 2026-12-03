package se.lofkvist.minibroker.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.TreeMap;
import java.util.List;
import java.util.Map;

public class OrderBook {

    private final String symbol;
    // price -> queue of orders at that price
    private final TreeMap<Long, ArrayDeque<Order>> bids = new TreeMap<>(Collections.reverseOrder()); // highest first
    private final TreeMap<Long, ArrayDeque<Order>> asks = new TreeMap<>(); // lowest first

    private long nextTradeId = 1; // the engine assigns trade ids

    public OrderBook(String symbol) {
        this.symbol = symbol;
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

        // Leftover: LIMIT → into the book, the others → cancelled
        if (order.remaining() > 0 && order.orderType() == OrderType.LIMIT) {
            // Orders remaining and LIMIT order → into the book
            if (order.side() == Side.BUY) {
                bids.computeIfAbsent(order.price(), p -> new ArrayDeque<>()).addLast(order);
            } else {
                asks.computeIfAbsent(order.price(), p -> new ArrayDeque<>()).addLast(order);
            }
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
            long qty = Math.min(incoming.remaining(), resting.remaining());

            Order buy = (incoming.side() == Side.BUY) ? incoming : resting;
            Order sell = (incoming.side() == Side.BUY) ? resting : incoming;
            trades.add(new Trade(nextTradeId++, buy.orderId(), sell.orderId(),
                    buy.accountId(), sell.accountId(), symbol, levelPrice, qty, incoming.createdAt()));

            incoming.fill(qty);
            resting.fill(qty);

            // Remove the resting order once it's used up, and the price level once it's
            // empty
            if (resting.remaining() == 0) {
                queue.pollFirst();
                if (queue.isEmpty()) {
                    opposite.remove(levelPrice);
                }
            }
        }
        return trades;
    }
}
