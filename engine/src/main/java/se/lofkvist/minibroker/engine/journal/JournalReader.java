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
// A crash during append can leave the last record half-written. The engine never saw
// that record, so it is dropped and the file is truncated to the last complete record.
// Damage anywhere else means the journal is corrupt.
public final class JournalReader {

    private static final int HEADER_BYTES = 8;
    private static final int MIN_BODY_BYTES = 9;

    private JournalReader() {
    }

    // Returns every complete record in sequence order and truncates a torn record at the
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
                long recordStart = position;

                if (size - position < HEADER_BYTES) {
                    tornAt = recordStart;
                    break;
                }
                ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES);
                readFully(channel, header, position);
                int length = header.getInt();
                int checksum = header.getInt();
                position += HEADER_BYTES;

                if (length < MIN_BODY_BYTES) {
                    throw new IOException("Corrupt journal: invalid record length " + length
                            + " at offset " + recordStart);
                }
                if (size - position < length) {
                    tornAt = recordStart;
                    break;
                }
                ByteBuffer body = ByteBuffer.allocate(length);
                readFully(channel, body, position);
                position += length;

                CRC32 crc = new CRC32();
                crc.update(body.array());
                if ((int) crc.getValue() != checksum) {
                    if (position == size) {
                        tornAt = recordStart;
                        break;
                    }
                    throw new IOException("Corrupt journal: checksum mismatch at offset " + recordStart);
                }

                JournalRecord record = decode(body.array(), recordStart);
                long expected = records.size() + 1L;
                if (record.sequence() != expected) {
                    throw new IOException("Corrupt journal: expected sequence " + expected + " but found "
                            + record.sequence() + " at offset " + recordStart);
                }
                records.add(record);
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

    private static JournalRecord decode(byte[] body, long offset) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        long sequence = in.readLong();
        byte type = in.readByte();

        JournalRecord record = switch (type) {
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

        if (in.available() != 0) {
            throw new IOException("Corrupt journal: trailing bytes in record at offset " + offset);
        }
        return record;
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
