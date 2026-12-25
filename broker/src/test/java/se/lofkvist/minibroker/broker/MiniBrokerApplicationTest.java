package se.lofkvist.minibroker.broker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import se.lofkvist.minibroker.broker.domain.AccountType;
import se.lofkvist.minibroker.broker.domain.OrderRequest;
import se.lofkvist.minibroker.broker.repository.OrderRepository;
import se.lofkvist.minibroker.engine.OrderType;
import se.lofkvist.minibroker.engine.Side;
import se.lofkvist.minibroker.engine.journal.JournalReader;

// Starts the whole Spring application: Flyway, the beans in BrokerConfiguration and
// startup recovery, against the database and journal from TestcontainersConfiguration.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class MiniBrokerApplicationTest {

    @Autowired
    Broker broker;

    @Autowired
    DataSource dataSource;

    @Value("${minibroker.journal}")
    Path journalPath;

    @Test
    void startupMigratesTheDatabaseAndOpensTheJournal() throws Exception {
        broker.createInstrument("SPRING-1", "Test instrument", 1, 1);

        assertTrue(Files.exists(journalPath));
    }

    @Test
    void placedOrderGoesThroughTheSequencerToTheJournal() throws Exception {
        broker.createInstrument("SPRING-2", "Test instrument", 1, 1);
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
