package se.lofkvist.minibroker.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import se.lofkvist.minibroker.engine.journal.JournalReader;
import se.lofkvist.minibroker.engine.journal.JournalRecord;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

class SequencerTest {

    private static final Instant CREATED_AT = Instant.ofEpochSecond(1_765_000_000L, 123_456_789);

    @TempDir
    Path dir;

    private Path journalPath;
    private JournalWriter writer;
    private MatchingEngine engine;
    private Sequencer sequencer;

    @BeforeEach
    void setUp() throws IOException {
        journalPath = dir.resolve("journal.bin");
        writer = new JournalWriter(journalPath);
        engine = new MatchingEngine();
        sequencer = new Sequencer(writer, engine, 1);
    }

    @AfterEach
    void tearDown() throws IOException {
        sequencer.close();
        writer.close();
    }

    // ---- Sequence numbers -------------------------------------------------------

    @Test
    void inputsGetConsecutiveSequenceNumbers() throws IOException {
        assertEquals(1, sequencer.submit(limit(1, 10, Side.BUY, 100, 5)).sequence());
        assertEquals(2, sequencer.cancel("VOLV-B", 1).sequence());
        assertEquals(3, sequencer.submit(limit(2, 10, Side.BUY, 100, 5)).sequence());
    }

    @Test
    void continuesFromTheGivenSequence() throws IOException {
        for (long sequence = 1; sequence <= 4; sequence++) {
            writer.append(new JournalRecord.Cancel(sequence, "VOLV-B", 99));
        }
        try (Sequencer resumed = new Sequencer(writer, engine, 5)) {
            assertEquals(5, resumed.submit(limit(1, 10, Side.BUY, 100, 5)).sequence());
        }
        assertEquals(5, JournalReader.readAll(journalPath).size());
    }

    // ---- Journaling -------------------------------------------------------------

    @Test
    void submittedOrderIsJournaledWithAllItsFields() throws IOException {
        Order order = limit(7, 10, Side.SELL, 25_000, 50);

        sequencer.submit(order);

        assertEquals(List.of(new JournalRecord.NewOrder(1, 7, 10, "c-7", "VOLV-B", Side.SELL,
                OrderType.LIMIT, 25_000, 50, CREATED_AT)), JournalReader.readAll(journalPath));
    }

    @Test
    void cancelIsJournaledEvenWhenNothingIsResting() throws IOException {
        Sequencer.CancelResult result = sequencer.cancel("VOLV-B", 42);

        assertTrue(result.cancelledQuantity().isEmpty());
        assertEquals(List.of(new JournalRecord.Cancel(1, "VOLV-B", 42)), JournalReader.readAll(journalPath));
    }

    // ---- Engine results ---------------------------------------------------------

    @Test
    void submitReturnsTheEnginesTrades() throws IOException {
        sequencer.submit(limit(1, 10, Side.SELL, 100, 5));

        List<Trade> trades = sequencer.submit(limit(2, 20, Side.BUY, 100, 3)).trades();

        assertEquals(1, trades.size());
        assertEquals(1, trades.get(0).sellOrderId());
        assertEquals(2, trades.get(0).buyOrderId());
        assertEquals(3, trades.get(0).quantity());
    }

    @Test
    void resultKeepsTheStatusFromMatchingAfterALaterFill() throws IOException {
        sequencer.submit(limit(1, 10, Side.SELL, 100, 5));
        Sequencer.OrderResult buy = sequencer.submit(limit(2, 20, Side.BUY, 100, 8));

        sequencer.submit(limit(3, 10, Side.SELL, 100, 3));

        assertEquals(OrderStatus.PARTIALLY_FILLED, buy.status());
        assertEquals(3, buy.remaining());
    }

    @Test
    void cancelReturnsTheRemainingQuantity() throws IOException {
        sequencer.submit(limit(1, 10, Side.BUY, 100, 5));

        assertEquals(OptionalLong.of(5), sequencer.cancel("VOLV-B", 1).cancelledQuantity());
        assertNull(engine.bestBid("VOLV-B"));
    }

    @Test
    void replayingTheJournalReproducesTheSameTrades() throws IOException {
        List<Trade> original = new ArrayList<>();
        original.addAll(sequencer.submit(limit(1, 10, Side.SELL, 100, 5)).trades());
        original.addAll(sequencer.submit(limit(2, 10, Side.SELL, 101, 5)).trades());
        sequencer.cancel("VOLV-B", 1);
        original.addAll(sequencer.submit(limit(3, 20, Side.BUY, 101, 8)).trades());

        MatchingEngine fresh = new MatchingEngine();
        List<Trade> replayed = new ArrayList<>();
        for (JournalRecord record : JournalReader.readAll(journalPath)) {
            switch (record) {
                case JournalRecord.NewOrder o -> replayed.addAll(fresh.processOrder(toOrder(o)));
                case JournalRecord.Cancel c -> fresh.cancel(c.symbol(), c.orderId());
            }
        }

        assertEquals(original, replayed);
    }

    // ---- Journal failure --------------------------------------------------------

    @Test
    void failedAppendIsRethrownAndTheEngineNeverSeesTheOrder() throws IOException {
        writer.close();

        assertThrows(IOException.class, () -> sequencer.submit(limit(1, 10, Side.BUY, 100, 5)));

        assertNull(engine.bestBid("VOLV-B"));
        assertTrue(JournalReader.readAll(journalPath).isEmpty());
    }

    @Test
    void sequencerRejectsAllInputAfterAFailedAppend() throws IOException {
        writer.close();
        assertThrows(IOException.class, () -> sequencer.cancel("VOLV-B", 1));

        assertThrows(IllegalStateException.class, () -> sequencer.submit(limit(1, 10, Side.BUY, 100, 5)));
        assertThrows(IllegalStateException.class, () -> sequencer.cancel("VOLV-B", 1));
    }

    // ---- Helpers ----------------------------------------------------------------

    private static Order limit(long orderId, long accountId, Side side, long price, long quantity) {
        return new Order(orderId, accountId, "c-" + orderId, "VOLV-B", side, OrderType.LIMIT, price,
                quantity, quantity, OrderStatus.NEW, CREATED_AT);
    }

    private static Order toOrder(JournalRecord.NewOrder o) {
        return new Order(o.orderId(), o.accountId(), o.clientOrderId(), o.symbol(), o.side(), o.orderType(),
                o.price(), o.quantity(), o.quantity(), OrderStatus.NEW, o.createdAt());
    }
}
