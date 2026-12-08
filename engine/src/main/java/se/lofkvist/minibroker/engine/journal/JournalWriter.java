package se.lofkvist.minibroker.engine.journal;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32;

import se.lofkvist.minibroker.engine.Side;

// Append-only journal of engine inputs. Not thread-safe: only the sequencer writes.
//
// File format, one record after another, all numbers big-endian:
//
//   length    int    number of bytes in body
//   checksum  int    CRC32 of body
//   body:
//     sequence  long
//     type      byte   TYPE_NEW_ORDER or TYPE_CANCEL
//     payload          the record's fields, in declaration order
//
// A record is forced to disk before append returns, and only then may the engine
// process it. A crash can therefore leave at most one torn record at the end, which
// JournalReader truncates.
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

    // Appends one record and forces it to disk before returning.
    public void append(JournalRecord record) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);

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

    @Override
    public void close() throws IOException {
        channel.close();
    }
}
