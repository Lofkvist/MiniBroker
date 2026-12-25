package se.lofkvist.minibroker.broker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;

// For @SpringBootTest classes: Postgres in Docker, with @ServiceConnection pointing the
// DataSource at it, and a fresh journal file. Spring caches the application context, so
// test classes with the same configuration share one database and one journal.
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:17");
    }

    @Bean
    DynamicPropertyRegistrar journal() throws IOException {
        Path journalPath = Files.createTempDirectory("minibroker").resolve("journal.bin");
        return registry -> registry.add("minibroker.journal", journalPath::toString);
    }
}
