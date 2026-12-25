package se.lofkvist.minibroker.broker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.postgresql.ds.PGSimpleDataSource;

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

public class Main {
    public static void main(String[] args) throws IOException, SQLException {
        // Defaults match compose.yaml.
        String dbUrl = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_URL"),
                "jdbc:postgresql://localhost:5433/minibroker");
        String dbUser = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_USER"), "minibroker");
        String dbPassword = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_PASSWORD"), "minibroker");
        Path journalPath = Path.of(Objects.requireNonNullElse(System.getenv("MINIBROKER_JOURNAL"),
                "data/journal.bin"));

        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(dbUrl);
        dataSource.setUser(dbUser);
        dataSource.setPassword(dbPassword);

        MigrateResult result = Flyway.configure()
                .dataSource(dataSource)
                .load()
                .migrate();

        // targetSchemaVersion is only set when something was migrated.
        String schemaVersion = Objects.requireNonNullElse(result.targetSchemaVersion,
                result.initialSchemaVersion);
        System.out.println("Flyway: " + result.migrationsExecuted
                + " migration(s) applied, schema version " + schemaVersion);

        if (journalPath.getParent() != null) {
            Files.createDirectories(journalPath.getParent());
        }
        // Reading first also truncates a torn record, so new appends follow the last
        // complete one.
        List<JournalRecord> records = JournalReader.readAll(journalPath);
        System.out.println("Journal: " + records.size() + " record(s) in " + journalPath);

        MatchingEngine engine = new MatchingEngine(1);
        List<Sequencer.Result> results = Replay.run(records, engine);

        AccountRepository accountRepository = new AccountRepository();
        PositionRepository positionRepository = new PositionRepository();
        OrderRepository orderRepository = new OrderRepository();
        TradeRepository tradeRepository = new TradeRepository();
        try (JournalWriter journal = new JournalWriter(journalPath)) {
            Sequencer sequencer = new Sequencer(journal, engine, records.size() + 1L);
            Broker broker = new Broker(dataSource, accountRepository, new LedgerRepository(),
                    new InstrumentRepository(), positionRepository, orderRepository, tradeRepository, engine,
                    sequencer);

            // Before the broker accepts requests.
            new Reconciler(dataSource, broker, accountRepository, positionRepository, orderRepository,
                    tradeRepository).reconcile(records, results);
        }
    }
}
