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

    // The operator created at startup, for tests that create instruments.
    public static final String OPERATOR_PASSWORD = "operator-test-password";
    // At least 256 bits, as HS256 requires.
    public static final String JWT_SECRET = "test-secret-that-is-at-least-thirty-two-bytes-long";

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

    // The lowest BCrypt cost keeps the many test logins fast; production uses the default.
    @Bean
    DynamicPropertyRegistrar security() {
        return registry -> {
            registry.add("minibroker.operator.password", () -> OPERATOR_PASSWORD);
            registry.add("minibroker.jwt.secret", () -> JWT_SECRET);
            registry.add("minibroker.security.bcrypt-strength", () -> "4");
        };
    }
}
