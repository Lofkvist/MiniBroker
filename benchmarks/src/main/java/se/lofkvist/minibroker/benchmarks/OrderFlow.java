package se.lofkvist.minibroker.benchmarks;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import se.lofkvist.minibroker.engine.MatchingEngine;
import se.lofkvist.minibroker.engine.Order;
import se.lofkvist.minibroker.engine.OrderStatus;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.journal.JournalRecord;

// A synthetic order flow, the same for every run: 50 % orders that rest, 40 % cancels
// of a resting order, 10 % orders that trade. The shares are an assumption, chosen
// because most orders on real exchanges are cancelled rather than filled and because
// they keep the book at a roughly constant size. This is not recorded market data.
//
// trades is the number of trades the flow gives, for checking that a benchmark did the
// work.
record OrderFlow(List<JournalRecord> prefill, List<JournalRecord> inputs, long trades) {

    private static final int PREFILL_ORDERS = 10_000;
    private static final int MAX_DISTANCE = 100;
    private static final int MEAN_DISTANCE = 10;
    private static final int ACCOUNTS = 1_000;

    static OrderFlow generate(long seed, int inputCount) {
        return new Generator(seed).generate(inputCount);
    }

    static Order toOrder(JournalRecord.NewOrder o) {
        return new Order(o.orderId(), o.accountId(), o.clientOrderId(), o.symbol(), o.side(), o.orderType(),
                o.price(), o.quantity(), o.quantity(), OrderStatus.NEW, o.createdAt());
    }

    // Runs the flow through an engine of its own while generating it, to know which
    // orders are resting and can be cancelled.
    private static final class Generator {

        private final Random random;
        private final MatchingEngine engine = new MatchingEngine();
        // May hold filled orders; they are dropped when picked.
        private final List<Order> resting = new ArrayList<>();
        private long sequence = 1;
        private long trades;

        Generator(long seed) {
            random = new Random(seed);
        }

        OrderFlow generate(int inputCount) {
            List<JournalRecord> prefill = new ArrayList<>();
            for (int i = 0; i < PREFILL_ORDERS; i++) {
                prefill.add(restingOrder());
            }
            List<JournalRecord> inputs = new ArrayList<>();
            for (int i = 0; i < inputCount; i++) {
                int percent = random.nextInt(100);
                if (percent < 50) {
                    inputs.add(restingOrder());
                } else if (percent < 90) {
                    inputs.add(cancel());
                } else {
                    inputs.add(tradingOrder());
                }
            }
            return new OrderFlow(List.copyOf(prefill), List.copyOf(inputs), trades);
        }

        // Never crosses the middle price, and most orders are close to it.
        private JournalRecord restingOrder() {
            long distance = 1 + Math.min(MAX_DISTANCE - 1,
                    (long) (-Math.log(1 - random.nextDouble()) * MEAN_DISTANCE));
            Side side = randomSide();
            long price = BenchmarkOrders.PRICE + (side == Side.BUY ? -distance : distance);
            return submit(side, OrderType.LIMIT, price, 1 + random.nextInt(ACCOUNTS));
        }

        // Accounts above ACCOUNTS never have resting orders, so there are no self-trades.
        private JournalRecord tradingOrder() {
            Side side = randomSide();
            long price = BenchmarkOrders.PRICE + (side == Side.BUY ? MAX_DISTANCE : -MAX_DISTANCE);
            return submit(side, OrderType.IOC, price, ACCOUNTS + 1 + random.nextInt(ACCOUNTS));
        }

        private JournalRecord submit(Side side, OrderType type, long price, long accountId) {
            long quantity = (1 + random.nextInt(5)) * BenchmarkOrders.QUANTITY;
            JournalRecord.NewOrder input = new JournalRecord.NewOrder(sequence, sequence, accountId,
                    BenchmarkOrders.CLIENT_ORDER_ID, BenchmarkOrders.SYMBOL, side, type, price, quantity,
                    BenchmarkOrders.CREATED_AT);
            sequence++;
            Order order = toOrder(input);
            trades += engine.processOrder(order).size();
            if (type == OrderType.LIMIT) {
                resting.add(order);
            }
            return input;
        }

        private JournalRecord cancel() {
            while (!resting.isEmpty()) {
                int index = random.nextInt(resting.size());
                Order order = resting.get(index);
                resting.set(index, resting.getLast());
                resting.removeLast();
                if (engine.cancel(order.symbol(), order.orderId()).isPresent()) {
                    return new JournalRecord.Cancel(sequence++, order.symbol(), order.orderId());
                }
            }
            throw new IllegalStateException("No resting order to cancel");
        }

        private Side randomSide() {
            return random.nextBoolean() ? Side.BUY : Side.SELL;
        }
    }
}
