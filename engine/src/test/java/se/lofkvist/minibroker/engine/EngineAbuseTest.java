package se.lofkvist.minibroker.engine;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import se.lofkvist.minibroker.engine.OrderBook.PriceLevel;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// Inputs an attacker could get through to the engine, and what must happen to them. Each test
// states the safe behaviour, so a failure is a weakness. Every test gets its own journal and engine.
class EngineAbuseTest {

    private static final Instant CREATED_AT = Instant.ofEpochSecond(1_765_000_000L);

    // writeUTF stores a string's length in two bytes, so the journal cannot hold more than this.
    private static final int JOURNAL_STRING_LIMIT = 65_535;

    @TempDir
    Path dir;

    private JournalWriter writer;
    private Sequencer sequencer;

    @BeforeEach
    void setUp() throws IOException {
        writer = new JournalWriter(dir.resolve("journal.bin"));
        sequencer = new Sequencer(writer, new MatchingEngine(), 1);
    }

    @AfterEach
    void tearDown() throws IOException {
        sequencer.close();
        writer.close();
    }

    // ---- Sequencer and journal --------------------------------------------------

    @Test
    void tooLongClientOrderIdIsRejectedWithoutStoppingTheSequencer() throws IOException {
        Order attack = limit(1, "x".repeat(JOURNAL_STRING_LIMIT + 1), "VOLV-B", Side.BUY, 100, 1);

        Exception thrown = assertThrows(Exception.class, () -> sequencer.submit(attack));

        assertAll(
                () -> assertInstanceOf(IllegalArgumentException.class, thrown),
                () -> assertEquals(OrderStatus.NEW,
                        sequencer.submit(limit(2, "c-2", "VOLV-B", Side.BUY, 100, 1)).status()));
    }

    @Test
    void tooLongSymbolInACancelIsRejectedWithoutStoppingTheSequencer() throws IOException {
        String symbol = "S".repeat(JOURNAL_STRING_LIMIT + 1);

        Exception thrown = assertThrows(Exception.class, () -> sequencer.cancel(symbol, 1));

        assertAll(
                () -> assertInstanceOf(IllegalArgumentException.class, thrown),
                () -> assertEquals(OrderStatus.NEW,
                        sequencer.submit(limit(2, "c-2", "VOLV-B", Side.BUY, 100, 1)).status()));
    }

    @Test
    void journalLimitCountsBytesNotCharacters() throws IOException {
        // '€' takes three bytes: 21 845 of them fill the limit exactly, one more is too many.
        Order fits = limit(1, "€".repeat(JOURNAL_STRING_LIMIT / 3), "VOLV-B", Side.BUY, 100, 1);
        Order tooLong = limit(2, "€".repeat(JOURNAL_STRING_LIMIT / 3 + 1), "VOLV-B", Side.BUY, 100, 1);

        assertEquals(1, sequencer.submit(fits).sequence());
        assertThrows(IllegalArgumentException.class, () -> sequencer.submit(tooLong));
        assertEquals(2, sequencer.submit(limit(3, "c-3", "VOLV-B", Side.BUY, 100, 1)).sequence());
    }

    // ---- Order book: defence in depth ---------------------------------------------
    // The broker never sends these, but a bug there or a damaged journal could.

    @Test
    void secondOrderWithTheSameIdIsRejected() {
        OrderBook book = new OrderBook("VOLV-B");
        book.processOrder(limit(1, "c-1", "VOLV-B", Side.BUY, 100, 5));

        assertThrows(IllegalArgumentException.class,
                () -> book.processOrder(limit(1, "c-1b", "VOLV-B", Side.BUY, 99, 5)));
    }

    @Test
    void orderWithoutQuantityIsRejected() {
        OrderBook book = new OrderBook("VOLV-B");

        assertThrows(IllegalArgumentException.class,
                () -> book.processOrder(limit(1, "c-1", "VOLV-B", Side.BUY, 100, 0)));
        assertEquals(List.<PriceLevel>of(), book.snapshot().bids());
    }

    // ---- Helpers ----------------------------------------------------------------

    private static Order limit(long orderId, String clientOrderId, String symbol, Side side, long price,
            long quantity) {
        return new Order(orderId, 10, clientOrderId, symbol, side, OrderType.LIMIT, price, quantity, quantity,
                OrderStatus.NEW, CREATED_AT);
    }
}
