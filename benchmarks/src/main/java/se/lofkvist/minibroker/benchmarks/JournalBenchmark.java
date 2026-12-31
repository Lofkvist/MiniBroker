package se.lofkvist.minibroker.benchmarks;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.journal.JournalReader;
import se.lofkvist.minibroker.engine.journal.JournalRecord;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// One journal append, next to the same bytes written without the journal's code. append
// minus writeAndForce is the cost of encoding and checksum; writeAndForce minus write is
// the cost of reaching the disk.
@State(Scope.Thread)
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 4)
@Fork(3)
public class JournalBenchmark {

    private Path journalPath;
    private JournalWriter journal;
    private long sequence;

    private Path rawPath;
    private FileChannel raw;
    private ByteBuffer recordBytes;

    @Setup(Level.Trial)
    public void open() throws IOException {
        journalPath = BenchmarkFiles.create("journal");
        journal = new JournalWriter(journalPath);
        sequence = 0;
        append();

        byte[] bytes = Files.readAllBytes(journalPath);
        recordBytes = ByteBuffer.allocate(bytes.length).put(bytes);
        rawPath = BenchmarkFiles.create("raw");
        raw = FileChannel.open(rawPath, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
    }

    // Keeps the unforced writes from filling the disk.
    @Setup(Level.Iteration)
    public void emptyRawFile() throws IOException {
        raw.truncate(0).force(true);
    }

    @Benchmark
    public void append() throws IOException {
        sequence++;
        journal.append(new JournalRecord.NewOrder(sequence, sequence, BenchmarkOrders.BUYER,
                BenchmarkOrders.CLIENT_ORDER_ID, BenchmarkOrders.SYMBOL, Side.BUY, OrderType.LIMIT,
                BenchmarkOrders.PRICE, BenchmarkOrders.QUANTITY, BenchmarkOrders.CREATED_AT));
    }

    // The least one durable append can cost on this disk.
    @Benchmark
    public void writeAndForce() throws IOException {
        write();
        raw.force(true);
    }

    // Reaches the operating system's memory only; a power failure can lose it.
    @Benchmark
    public void write() throws IOException {
        recordBytes.rewind();
        while (recordBytes.hasRemaining()) {
            raw.write(recordBytes);
        }
    }

    // Reads the journal back: every append must have left a complete record.
    @TearDown(Level.Trial)
    public void verifyAndDelete() throws IOException {
        journal.close();
        raw.close();
        int records = JournalReader.readAll(journalPath).size();
        Files.delete(journalPath);
        Files.delete(rawPath);
        if (records != sequence) {
            throw new IllegalStateException("Expected " + sequence + " records in the journal, was " + records);
        }
    }
}
