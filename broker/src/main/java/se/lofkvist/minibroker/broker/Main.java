package se.lofkvist.minibroker.broker;

import java.util.Objects;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.postgresql.ds.PGSimpleDataSource;

import se.lofkvist.minibroker.broker.repository.AccountRepository;
import se.lofkvist.minibroker.broker.repository.InstrumentRepository;
import se.lofkvist.minibroker.broker.repository.LedgerRepository;
import se.lofkvist.minibroker.broker.repository.OrderRepository;
import se.lofkvist.minibroker.broker.repository.PositionRepository;
import se.lofkvist.minibroker.engine.MatchingEngine;

public class Main {
    public static void main(String[] args) {
        // Database settings from the environment, defaulting to the Compose database.
        String dbUrl = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_URL"),
                "jdbc:postgresql://localhost:5433/minibroker");
        String dbUser = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_USER"), "minibroker");
        String dbPassword = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_PASSWORD"), "minibroker");

        // One DataSource for the whole app: Flyway and the Broker get connections from it.
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(dbUrl);
        dataSource.setUser(dbUser);
        dataSource.setPassword(dbPassword);

        // Apply pending migrations (src/main/resources/db/migration) before anything else.
        MigrateResult result = Flyway.configure()
                .dataSource(dataSource)
                .load()
                .migrate();

        // targetSchemaVersion is only set when something was migrated.
        String schemaVersion = Objects.requireNonNullElse(result.targetSchemaVersion,
                result.initialSchemaVersion);
        System.out.println("Flyway: " + result.migrationsExecuted
                + " migration(s) applied, schema version " + schemaVersion);

        Broker broker = new Broker(dataSource, new AccountRepository(), new LedgerRepository(),
                new InstrumentRepository(), new PositionRepository(), new OrderRepository(),
                new MatchingEngine(1));
    }
}
