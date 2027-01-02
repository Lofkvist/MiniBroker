package se.lofkvist.minibroker.engine.journal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

class JournalTest {

    // Header (8) + sequence (8) + type (1) + UTF symbol (2 + 6) + orderId (8).
    private static final int CANCEL_RECORD_BYTES = 33;
    private static final int HEADER_BYTES = 8;

    @TempDir
    Path dir;

    private Path journal() {
        return dir.resolve("journal.bin");
    }

    // ---- Round trip -------------------------------------------------------------

    @Test
    void missingFileIsAnEmptyJournal() throws IOException {
        assertTrue(JournalReader.readAll(journal()).isEmpty());
        assertTrue(Files.notExists(journal()));
    }

    @Test
    void recordsAreReadBackExactlyAsWritten() throws IOException {
        List<JournalRecord> written = List.of(
                newOrder(1, Side.BUY, OrderType.LIMIT),
                newOrder(2, Side.SELL, OrderType.IOC),
                cancel(3),
                newOrder(4, Side.BUY, OrderType.FOK),
                newOrder(5, Side.SELL, OrderType.MARKET));
        write(written);

        assertEquals(written, JournalReader.readAll(journal()));
    }

    @Test
    void cleanJournalIsNotTruncated() throws IOException {
        write(List.of(newOrder(1, Side.BUY, OrderType.LIMIT), cancel(2)));
        long size = Files.size(journal());

        JournalReader.readAll(journal());

        assertEquals(size, Files.size(journal()));
    }

    // ---- Groups -----------------------------------------------------------------

    @Test
    void groupsAndSingleRecordsAreReadBackInOrder() throws IOException {
        try (JournalWriter writer = new JournalWriter(journal())) {
            writer.append(cancel(1));
            writer.append(List.of(newOrder(2, Side.BUY, OrderType.LIMIT), cancel(3), cancel(4)));
            writer.append(cancel(5));
        }

        assertEquals(List.of(cancel(1), newOrder(2, Side.BUY, OrderType.LIMIT), cancel(3), cancel(4), cancel(5)),
                JournalReader.readAll(journal()));
    }

    // Cut anywhere, the group is gone as a whole and the record before it is intact.
    @Test
    void tornGroupIsDroppedCompletely() throws IOException {
        for (int keptBytes = 0; keptBytes < 3 * CANCEL_RECORD_BYTES - 2 * HEADER_BYTES; keptBytes++) {
            Files.deleteIfExists(journal());
            writeOneRecordAndAGroupOfThree();
            truncateTo(CANCEL_RECORD_BYTES + keptBytes);

            assertEquals(List.of(cancel(1)), JournalReader.readAll(journal()), "kept bytes: " + keptBytes);
            assertEquals(CANCEL_RECORD_BYTES, Files.size(journal()), "kept bytes: " + keptBytes);
        }
    }

    // A crash can leave the start of the last group unwritten but not its end.
    @Test
    void lastGroupDamagedInTheMiddleIsDroppedCompletely() throws IOException {
        writeOneRecordAndAGroupOfThree();
        flipByte(CANCEL_RECORD_BYTES + HEADER_BYTES + 3);

        assertEquals(List.of(cancel(1)), JournalReader.readAll(journal()));
        assertEquals(CANCEL_RECORD_BYTES, Files.size(journal()));
    }

    @Test
    void damagedGroupBeforeTheLastIsAnError() throws IOException {
        writeOneRecordAndAGroupOfThree();
        write(List.of(cancel(5)));
        flipByte(CANCEL_RECORD_BYTES + HEADER_BYTES + 3);

        assertThrows(IOException.class, () -> JournalReader.readAll(journal()));
    }

    @Test
    void rejectedRecordLeavesNothingOfItsGroup() throws IOException {
        JournalRecord tooLong = new JournalRecord.Cancel(2, "S".repeat(JournalWriter.MAX_STRING_BYTES + 1), 1);
        try (JournalWriter writer = new JournalWriter(journal())) {
            assertThrows(IllegalArgumentException.class, () -> writer.append(List.of(cancel(1), tooLong)));
        }

        assertEquals(0, Files.size(journal()));
    }

    // ---- Torn tail --------------------------------------------------------------

    @Test
    void tornHeaderAtEndIsTruncated() throws IOException {
        write(List.of(cancel(1), cancel(2)));
        long cleanSize = Files.size(journal());
        appendRaw(new byte[] { 0, 0, 0 });

        List<JournalRecord> records = JournalReader.readAll(journal());

        assertEquals(List.of(cancel(1), cancel(2)), records);
        assertEquals(cleanSize, Files.size(journal()));
    }

    @Test
    void tornBodyAtEndIsTruncated() throws IOException {
        write(List.of(cancel(1), cancel(2)));
        truncateTo(Files.size(journal()) - 5);

        List<JournalRecord> records = JournalReader.readAll(journal());

        assertEquals(List.of(cancel(1)), records);
        assertEquals(CANCEL_RECORD_BYTES, Files.size(journal()));
    }

    @Test
    void badChecksumOnLastRecordIsTreatedAsTorn() throws IOException {
        write(List.of(cancel(1), cancel(2)));
        flipByte(Files.size(journal()) - 1);

        List<JournalRecord> records = JournalReader.readAll(journal());

        assertEquals(List.of(cancel(1)), records);
        assertEquals(CANCEL_RECORD_BYTES, Files.size(journal()));
    }

    @Test
    void appendingAfterTruncationContinuesFromLastCompleteRecord() throws IOException {
        write(List.of(cancel(1), cancel(2)));
        truncateTo(Files.size(journal()) - 5);
        JournalReader.readAll(journal());

        write(List.of(cancel(2), cancel(3)));

        assertEquals(List.of(cancel(1), cancel(2), cancel(3)), JournalReader.readAll(journal()));
    }

    // ---- Damage -----------------------------------------------------------------

    @Test
    void damagedMiddleRecordIsAnError() throws IOException {
        write(List.of(cancel(1), cancel(2), cancel(3)));
        long sizeBefore = Files.size(journal());
        flipByte(CANCEL_RECORD_BYTES + 20);

        assertThrows(IOException.class, () -> JournalReader.readAll(journal()));
        assertEquals(sizeBefore, Files.size(journal()));
    }

    @Test
    void sequenceGapIsAnError() throws IOException {
        write(List.of(cancel(1), cancel(3)));

        assertThrows(IOException.class, () -> JournalReader.readAll(journal()));
    }

    @Test
    void repeatedSequenceIsAnError() throws IOException {
        write(List.of(cancel(1), cancel(1)));

        assertThrows(IOException.class, () -> JournalReader.readAll(journal()));
    }

    @Test
    void journalNotStartingAtOneIsAnError() throws IOException {
        write(List.of(cancel(2)));

        assertThrows(IOException.class, () -> JournalReader.readAll(journal()));
    }

    // ---- Helpers ----------------------------------------------------------------

    private static JournalRecord.NewOrder newOrder(long sequence, Side side, OrderType type) {
        long price = type == OrderType.MARKET ? 0 : 25_000;
        return new JournalRecord.NewOrder(sequence, 100 + sequence, 7, "c-" + sequence, "VOLV-B",
                side, type, price, 50, Instant.ofEpochSecond(1_765_000_000L, 123_456_789));
    }

    private static JournalRecord.Cancel cancel(long sequence) {
        return new JournalRecord.Cancel(sequence, "VOLV-B", 100 + sequence);
    }

    private void writeOneRecordAndAGroupOfThree() throws IOException {
        try (JournalWriter writer = new JournalWriter(journal())) {
            writer.append(cancel(1));
            writer.append(List.of(cancel(2), cancel(3), cancel(4)));
        }
    }

    // One group per record.
    private void write(List<JournalRecord> records) throws IOException {
        try (JournalWriter writer = new JournalWriter(journal())) {
            for (JournalRecord record : records) {
                writer.append(record);
            }
        }
    }

    private void appendRaw(byte[] bytes) throws IOException {
        Files.write(journal(), bytes, StandardOpenOption.APPEND);
    }

    private void truncateTo(long size) throws IOException {
        try (FileChannel channel = FileChannel.open(journal(), StandardOpenOption.WRITE)) {
            channel.truncate(size);
        }
    }

    private void flipByte(long offset) throws IOException {
        try (FileChannel channel = FileChannel.open(journal(), StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            ByteBuffer one = ByteBuffer.allocate(1);
            channel.read(one, offset);
            one.flip();
            byte flipped = (byte) ~one.get();
            channel.write(ByteBuffer.wrap(new byte[] { flipped }), offset);
        }
    }
}
