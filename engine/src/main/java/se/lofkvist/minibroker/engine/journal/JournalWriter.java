package se.lofkvist.minibroker.engine.journal;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.zip.CRC32;

import se.lofkvist.minibroker.engine.Side;

// Append-only journal of engine inputs. Not thread-safe: only the sequencer writes.
//
// File format, one group after another, all numbers big-endian:
//
//   length    int    number of bytes in body
//   checksum  int    CRC32 of body
//   body: one or more records, each:
//     sequence  long
//     type      byte   TYPE_NEW_ORDER or TYPE_CANCEL
//     payload          the record's fields, in declaration order
//
// A group is forced to disk before append returns, and only then may the engine process
// its records. A crash can therefore leave at most one torn group at the end, which
// JournalReader truncates. The checksum covers the whole group because a crash can leave
// any part of it unwritten, not only the end.
public class JournalWriter implements AutoCloseable {

    // Fixed codes rather than enum ordinals, so reordering an enum cannot change the
    // meaning of existing files.
    static final byte TYPE_NEW_ORDER = 1;
    static final byte TYPE_CANCEL = 2;
    private final FileChannel channel;

    // Creates the file if it does not exist.
    public JournalWriter(Path path) throws IOException {
        channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.APPEND);
    }

    // Most bytes a string may take: writeUTF stores the length in two bytes.
    public static final int MAX_STRING_BYTES = 65_535;

    // Throws IllegalArgumentException if append would reject the record.
    public static void validate(JournalRecord record) {
        switch (record) {
            case JournalRecord.NewOrder o -> {
                requireFits("Client order id", o.clientOrderId());
                requireFits("Symbol", o.symbol());
            }
            case JournalRecord.Cancel c -> requireFits("Symbol", c.symbol());
        }
    }

    // A group of one.
    public void append(JournalRecord record) throws IOException {
        append(List.of(record));
    }

    // Appends the records as one group and forces it to disk once before returning. After
    // a crash, either all of them are in the journal or none. A string that does not fit
    // the format is an IllegalArgumentException, thrown before anything is written, so it
    // does not leave a torn group.
    public void append(List<JournalRecord> group) throws IOException {
        if (group.isEmpty()) {
            throw new IllegalArgumentException("A journal group must not be empty");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        for (JournalRecord record : group) {
            validate(record);
            encode(record, out);
        }

        byte[] body = bytes.toByteArray();
        CRC32 crc = new CRC32();
        crc.update(body);
        long checksum = crc.getValue();
        ByteBuffer buffer = ByteBuffer.allocate(4 + 4 + body.length);
        buffer.putInt(body.length);
        buffer.putInt((int) checksum);
        buffer.put(body);
        buffer.flip();
        while (buffer.hasRemaining()) {
            channel.write(buffer);
        }

        channel.force(true);
    }

    private static void encode(JournalRecord record, DataOutputStream out) throws IOException {
        out.writeLong(record.sequence());
        switch (record) {
            case JournalRecord.NewOrder o -> {
                out.writeByte(TYPE_NEW_ORDER);
                out.writeLong(o.orderId());
                out.writeLong(o.accountId());
                out.writeUTF(o.clientOrderId());
                out.writeUTF(o.symbol());
                out.writeByte(o.side() == Side.BUY ? 1 : 2);
                out.writeByte(switch (o.orderType()) {
                    case LIMIT -> 1;
                    case MARKET -> 2;
                    case IOC -> 3;
                    case FOK -> 4;
                });
                out.writeLong(o.price());
                out.writeLong(o.quantity());
                out.writeLong(o.createdAt().getEpochSecond());
                out.writeInt(o.createdAt().getNano());
            }
            case JournalRecord.Cancel c -> {
                out.writeByte(TYPE_CANCEL);
                out.writeUTF(c.symbol());
                out.writeLong(c.orderId());
            }
        }
    }

    private static void requireFits(String field, String value) {
        long bytes = modifiedUtf8Length(value);
        if (bytes > MAX_STRING_BYTES) {
            throw new IllegalArgumentException(field + " must be at most " + MAX_STRING_BYTES
                    + " bytes in the journal, was " + bytes);
        }
    }

    // The length writeUTF would write: one byte for U+0001 to U+007F, two for U+0000 and
    // up to U+07FF, three for the rest.
    private static long modifiedUtf8Length(String value) {
        long bytes = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 0x0001 && c <= 0x007F) {
                bytes += 1;
            } else if (c <= 0x07FF) {
                bytes += 2;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    @Override
    public void close() throws IOException {
        channel.close();
    }
}
