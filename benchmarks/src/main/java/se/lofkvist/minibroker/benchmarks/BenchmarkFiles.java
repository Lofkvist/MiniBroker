package se.lofkvist.minibroker.benchmarks;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

// Where the benchmarks write their files. Set by BenchmarkRunner rather than taken from
// the system's temporary directory: they must be on a Docker volume, not in the
// container's layered file system or in memory, where a flush costs something else.
final class BenchmarkFiles {

    static final String DIRECTORY_PROPERTY = "minibroker.benchmark.directory";

    private BenchmarkFiles() {
    }

    // The caller deletes the file.
    static Path create(String prefix) throws IOException {
        String directory = System.getProperty(DIRECTORY_PROPERTY);
        if (directory == null) {
            throw new IllegalStateException("System property " + DIRECTORY_PROPERTY + " is not set");
        }
        return Files.createTempFile(Path.of(directory), prefix, ".bin");
    }
}
