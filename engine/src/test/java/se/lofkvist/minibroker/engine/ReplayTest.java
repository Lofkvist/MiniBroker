package se.lofkvist.minibroker.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import se.lofkvist.minibroker.engine.journal.JournalReader;
import se.lofkvist.minibroker.engine.journal.JournalRecord;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

class ReplayTest {

    private static final Instant CREATED_AT = Instant.ofEpochSecond(1_765_000_000L, 123_456_789);

    @TempDir
    Path dir;

    @Test
    void emptyJournalLeavesTheEngineEmpty() {
        MatchingEngine engine = new MatchingEngine(1);

        assertTrue(Replay.run(List.of(), engine).isEmpty());
        assertNull(engine.bestBid("VOLV-B"));
        assertNull(engine.bestAsk("VOLV-B"));
    }

    @Test
    void replayReturnsWhatTheSequencerReturned() throws IOException {
        Path journalPath = dir.resolve("journal.bin");
        List<Sequencer.Result> original = new ArrayList<>();
        try (JournalWriter writer = new JournalWriter(journalPath)) {
            Sequencer sequencer = new Sequencer(writer, new MatchingEngine(1), 1);
            original.add(sequencer.submit(limit(1, 10, Side.SELL, 100, 5)));
            original.add(sequencer.submit(limit(2, 10, Side.SELL, 101, 5)));
            original.add(sequencer.submit(limit(3, 20, Side.BUY, 101, 8))); // fills 1, part of 2
            original.add(sequencer.cancel("VOLV-B", 2)); // cancels the 2 left of order 2
            original.add(sequencer.cancel("VOLV-B", 1)); // already filled: nothing to cancel
            original.add(sequencer.submit(order(4, 20, Side.BUY, OrderType.IOC, 101, 3))); // nothing left to buy
        }

        List<Sequencer.Result> replayed = Replay.run(JournalReader.readAll(journalPath), new MatchingEngine(1));

        assertEquals(original, replayed);
    }

    @Test
    void resultsKeepTheStatusFromMatchingNotTheFinalOne() {
        List<JournalRecord> records = List.of(
                newOrder(1, limit(1, 10, Side.SELL, 100, 5)),
                newOrder(2, limit(2, 20, Side.BUY, 100, 8)),
                newOrder(3, limit(3, 10, Side.SELL, 100, 3)));

        List<Sequencer.Result> results = Replay.run(records, new MatchingEngine(1));

        Sequencer.OrderResult buy = (Sequencer.OrderResult) results.get(1);
        assertEquals(OrderStatus.PARTIALLY_FILLED, buy.status());
        assertEquals(3, buy.remaining());
    }

    @Test
    void replayRebuildsTheRestingOrders() {
        MatchingEngine engine = new MatchingEngine(1);
        List<JournalRecord> records = List.of(
                newOrder(1, limit(1, 10, Side.BUY, 99, 5)),
                newOrder(2, limit(2, 10, Side.SELL, 102, 5)),
                newOrder(3, limit(3, 10, Side.BUY, 100, 5)),
                new JournalRecord.Cancel(4, "VOLV-B", 3));

        Replay.run(records, engine);

        assertEquals(99, engine.bestBid("VOLV-B"));
        assertEquals(102, engine.bestAsk("VOLV-B"));
    }

    @Test
    void tradeIdsContinueAfterTheReplayedTrades() {
        MatchingEngine engine = new MatchingEngine(1);
        List<JournalRecord> records = List.of(
                newOrder(1, limit(1, 10, Side.SELL, 100, 10)),
                newOrder(2, limit(2, 20, Side.BUY, 100, 4)));
        Replay.run(records, engine);

        List<Trade> trades = engine.processOrder(limit(3, 20, Side.BUY, 100, 4));

        assertEquals(2, trades.get(0).tradeId());
    }

    @Test
    void cancelOfAnOrderThatIsNotRestingReturnsEmpty() {
        List<Sequencer.Result> results = Replay.run(
                List.of(new JournalRecord.Cancel(1, "VOLV-B", 42)), new MatchingEngine(1));

        assertEquals(new Sequencer.CancelResult(1, OptionalLong.empty()), results.get(0));
    }

    // ---- Helpers ----------------------------------------------------------------

    private static Order order(long orderId, long accountId, Side side, OrderType type, long price, long quantity) {
        return new Order(orderId, accountId, "c-" + orderId, "VOLV-B", side, type, price, quantity, quantity,
                OrderStatus.NEW, CREATED_AT);
    }

    private static Order limit(long orderId, long accountId, Side side, long price, long quantity) {
        return order(orderId, accountId, side, OrderType.LIMIT, price, quantity);
    }

    private static JournalRecord.NewOrder newOrder(long sequence, Order o) {
        return new JournalRecord.NewOrder(sequence, o.orderId(), o.accountId(), o.clientOrderId(), o.symbol(),
                o.side(), o.orderType(), o.price(), o.quantity(), o.createdAt());
    }
}
