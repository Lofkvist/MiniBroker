package se.lofkvist.minibroker.broker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import se.lofkvist.minibroker.broker.domain.AccountType;
import se.lofkvist.minibroker.broker.domain.OrderRequest;
import se.lofkvist.minibroker.broker.repository.InstrumentRepository;
import se.lofkvist.minibroker.broker.repository.OrderRepository;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.journal.JournalReader;

// Starts the whole Spring application: Flyway, the beans in BrokerConfiguration and
// startup recovery, against Postgres in Docker. @ServiceConnection points the
// DataSource at the container; the journal goes to a fresh temporary directory.
@Testcontainers
@SpringBootTest
class MiniBrokerApplicationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17");

    static Path journalPath;

    @DynamicPropertySource
    static void journal(DynamicPropertyRegistry registry) throws IOException {
        journalPath = Files.createTempDirectory("minibroker").resolve("journal.bin");
        registry.add("minibroker.journal", journalPath::toString);
    }

    @Autowired
    Broker broker;

    @Autowired
    DataSource dataSource;

    @Test
    void startupMigratesTheDatabaseAndOpensTheJournal() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            new InstrumentRepository().insertInstrument(conn, "SPRING-1", "Test instrument", 1, 1);
        }
        assertTrue(Files.exists(journalPath));
    }

    @Test
    void placedOrderGoesThroughTheSequencerToTheJournal() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            new InstrumentRepository().insertInstrument(conn, "SPRING-2", "Test instrument", 1, 1);
        }
        long buyer = broker.createAccount(AccountType.CUSTOMER, "Customer");
        broker.deposit(buyer, 100_000, "test-deposit-spring");

        long orderId = broker.placeOrder(
                new OrderRequest(buyer, "client-spring", "SPRING-2", Side.BUY, OrderType.LIMIT, 100L, 10));

        long sequence;
        try (Connection conn = dataSource.getConnection()) {
            sequence = new OrderRepository().findById(conn, orderId).orElseThrow().sequence();
        }
        assertEquals(sequence, JournalReader.readAll(journalPath).size());
    }
}
