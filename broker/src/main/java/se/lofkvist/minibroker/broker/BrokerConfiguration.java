package se.lofkvist.minibroker.broker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

import javax.sql.DataSource;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;

import se.lofkvist.minibroker.broker.repository.AccountRepository;
import se.lofkvist.minibroker.broker.repository.InstrumentRepository;
import se.lofkvist.minibroker.broker.repository.LedgerRepository;
import se.lofkvist.minibroker.broker.repository.OrderRepository;
import se.lofkvist.minibroker.broker.repository.PositionRepository;
import se.lofkvist.minibroker.broker.repository.TradeRepository;
import se.lofkvist.minibroker.engine.MatchingEngine;
import se.lofkvist.minibroker.engine.Replay;
import se.lofkvist.minibroker.engine.Sequencer;
import se.lofkvist.minibroker.engine.journal.JournalReader;
import se.lofkvist.minibroker.engine.journal.JournalRecord;
import se.lofkvist.minibroker.engine.journal.JournalWriter;

// The broker's beans. Startup recovery runs while they are created: Spring opens the
// HTTP port only after every bean exists, so no request can arrive before the journal
// is replayed and the database reconciled.
@Configuration
class BrokerConfiguration {

    private static final Logger log = LoggerFactory.getLogger(BrokerConfiguration.class);
    private static final String BEARER_SCHEME = "bearer";

    // The heading of the generated API description at /v3/api-docs and of Swagger UI at
    // /swagger-ui.html. The endpoints themselves are read from the controllers. The bearer
    // scheme gives Swagger UI its Authorize button: a token pasted there is sent with
    // every request made from the page.
    @Bean
    OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("MiniBroker")
                        .description("A small stock broker and exchange. Money is in öre, quantities in shares. "
                                + "Register at POST /users, get a token at POST /auth/token, then press "
                                + "Authorize and paste it.")
                        .version("0.1"))
                .components(new Components().addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
    }

    // The journal as found at startup, and the engine rebuilt from it by Replay.
    record RecoveredJournal(List<JournalRecord> records, List<Sequencer.Result> results, MatchingEngine engine) {
    }

    @Bean
    RecoveredJournal recoveredJournal(@Value("${minibroker.journal}") Path journalPath) throws IOException {
        if (journalPath.getParent() != null) {
            Files.createDirectories(journalPath.getParent());
        }
        // Reading also truncates a torn record, so the writer appends after the last
        // complete one.
        List<JournalRecord> records = JournalReader.readAll(journalPath);
        MatchingEngine engine = new MatchingEngine();
        List<Sequencer.Result> results = Replay.run(records, engine);
        log.info("Replayed {} journal record(s) from {}", records.size(), journalPath.toAbsolutePath());
        return new RecoveredJournal(records, results, engine);
    }

    @Bean
    MatchingEngine matchingEngine(RecoveredJournal recovered) {
        return recovered.engine();
    }

    @Bean(destroyMethod = "close")
    @DependsOn("recoveredJournal")
    JournalWriter journalWriter(@Value("${minibroker.journal}") Path journalPath) throws IOException {
        return new JournalWriter(journalPath);
    }

    // Closed before the journal, which it still writes the waiting orders to.
    @Bean(destroyMethod = "close")
    Sequencer sequencer(JournalWriter journal, RecoveredJournal recovered) {
        return new Sequencer(journal, recovered.engine(), recovered.records().size() + 1L);
    }

    @Bean
    AccountRepository accountRepository() {
        return new AccountRepository();
    }

    @Bean
    LedgerRepository ledgerRepository() {
        return new LedgerRepository();
    }

    @Bean
    InstrumentRepository instrumentRepository() {
        return new InstrumentRepository();
    }

    @Bean
    PositionRepository positionRepository() {
        return new PositionRepository();
    }

    @Bean
    OrderRepository orderRepository() {
        return new OrderRepository();
    }

    @Bean
    TradeRepository tradeRepository() {
        return new TradeRepository();
    }

    // Reconciles before returning, so the Broker bean only exists once the database is
    // level with the engine. Flyway must have migrated the schema first.
    @Bean
    @DependsOnDatabaseInitialization
    Broker broker(DataSource dataSource, AccountRepository accountRepository, LedgerRepository ledgerRepository,
            InstrumentRepository instrumentRepository, PositionRepository positionRepository,
            OrderRepository orderRepository, TradeRepository tradeRepository, MatchingEngine engine,
            Sequencer sequencer, RecoveredJournal recovered) throws SQLException {
        Broker broker = new Broker(dataSource, accountRepository, ledgerRepository, instrumentRepository,
                positionRepository, orderRepository, tradeRepository, engine, sequencer);
        new Reconciler(dataSource, broker, accountRepository, positionRepository, orderRepository,
                tradeRepository).reconcile(recovered.records(), recovered.results());
        log.info("Reconciled the database with the engine");
        return broker;
    }
}
