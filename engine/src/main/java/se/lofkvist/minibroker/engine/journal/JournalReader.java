package se.lofkvist.minibroker.engine.journal;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;

// Reads the journal back for replay. The file format is described in JournalWriter.
//
// A crash during append can leave the last group half-written. The engine never saw any
// of its records, so it is dropped and the file is truncated to the last complete group.
// Damage anywhere else means the journal is corrupt.
public final class JournalReader {

    private static final int HEADER_BYTES = 8;
    private static final int MIN_BODY_BYTES = 9;

    private JournalReader() {
    }

    // Returns every complete record in sequence order and truncates a torn group at the
    // end of the file. A missing file is an empty journal.
    public static List<JournalRecord> readAll(Path path) throws IOException {
        if (!Files.exists(path)) {
            return List.of();
        }

        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            List<JournalRecord> records = new ArrayList<>();
            long size = channel.size();
            long position = 0;
            long tornAt = -1;

            while (position < size) {
                long groupStart = position;

                if (size - position < HEADER_BYTES) {
                    tornAt = groupStart;
                    break;
                }
                ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES);
                readFully(channel, header, position);
                int length = header.getInt();
                int checksum = header.getInt();
                position += HEADER_BYTES;

                if (length < MIN_BODY_BYTES) {
                    throw new IOException("Corrupt journal: invalid group length " + length
                            + " at offset " + groupStart);
                }
                if (size - position < length) {
                    tornAt = groupStart;
                    break;
                }
                ByteBuffer body = ByteBuffer.allocate(length);
                readFully(channel, body, position);
                position += length;

                CRC32 crc = new CRC32();
                crc.update(body.array());
                if ((int) crc.getValue() != checksum) {
                    if (position == size) {
                        tornAt = groupStart;
                        break;
                    }
                    throw new IOException("Corrupt journal: checksum mismatch at offset " + groupStart);
                }

                DataInputStream in = new DataInputStream(new ByteArrayInputStream(body.array()));
                while (in.available() > 0) {
                    JournalRecord record = decode(in, groupStart);
                    long expected = records.size() + 1L;
                    if (record.sequence() != expected) {
                        throw new IOException("Corrupt journal: expected sequence " + expected + " but found "
                                + record.sequence() + " at offset " + groupStart);
                    }
                    records.add(record);
                }
            }

            if (tornAt >= 0) {
                channel.truncate(tornAt).force(true);
            }
            return records;
        }
    }

    private static void readFully(FileChannel channel, ByteBuffer buffer, long offset) throws IOException {
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, offset + buffer.position()) < 0) {
                throw new EOFException("Journal ended unexpectedly at offset " + offset);
            }
        }
        buffer.flip();
    }

    // Reads one record. offset is where its group starts, for error messages.
    private static JournalRecord decode(DataInputStream in, long offset) throws IOException {
        try {
            return decodeFields(in, offset);
        } catch (EOFException e) {
            throw new IOException("Corrupt journal: incomplete record in the group at offset " + offset, e);
        }
    }

    private static JournalRecord decodeFields(DataInputStream in, long offset) throws IOException {
        long sequence = in.readLong();
        byte type = in.readByte();

        return switch (type) {
            case JournalWriter.TYPE_NEW_ORDER -> new JournalRecord.NewOrder(
                    sequence,
                    in.readLong(),
                    in.readLong(),
                    in.readUTF(),
                    in.readUTF(),
                    decodeSide(in.readByte(), offset),
                    decodeOrderType(in.readByte(), offset),
                    in.readLong(),
                    in.readLong(),
                    Instant.ofEpochSecond(in.readLong(), in.readInt()));
            case JournalWriter.TYPE_CANCEL -> new JournalRecord.Cancel(
                    sequence,
                    in.readUTF(),
                    in.readLong());
            default -> throw new IOException("Corrupt journal: unknown record type " + type
                    + " at offset " + offset);
        };
    }

    private static Side decodeSide(byte code, long offset) throws IOException {
        return switch (code) {
            case 1 -> Side.BUY;
            case 2 -> Side.SELL;
            default -> throw new IOException("Corrupt journal: unknown side " + code + " at offset " + offset);
        };
    }

    private static OrderType decodeOrderType(byte code, long offset) throws IOException {
        return switch (code) {
            case 1 -> OrderType.LIMIT;
            case 2 -> OrderType.MARKET;
            case 3 -> OrderType.IOC;
            case 4 -> OrderType.FOK;
            default -> throw new IOException("Corrupt journal: unknown order type " + code
                    + " at offset " + offset);
        };
    }
}
