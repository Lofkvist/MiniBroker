package se.lofkvist.minibroker.broker;

import java.sql.SQLException;
import java.util.Objects;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.postgresql.ds.PGSimpleDataSource;

public class Main {
    public static void main(String[] args) throws SQLException {
        // Database settings from the environment, defaulting to the Docker Compose
        // database.
        String dbUrl = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_URL"),
                "jdbc:postgresql://localhost:5433/minibroker");
        String dbUser = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_USER"), "minibroker");
        String dbPassword = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_PASSWORD"), "minibroker");

        // One DataSource for the whole app: Flyway and the Broker get their connections
        // from it.
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(dbUrl);
        dataSource.setUser(dbUser);
        dataSource.setPassword(dbPassword);

        // Apply any pending migrations from src/main/resources/db/migration before
        // anything else runs.
        MigrateResult result = Flyway.configure()
                .dataSource(dataSource)
                .load()
                .migrate();
        // targetSchemaVersion is only set when something was migrated; otherwise the
        // version is unchanged.
        String schemaVersion = Objects.requireNonNullElse(result.targetSchemaVersion,
                result.initialSchemaVersion);
        System.out.println("Flyway: " + result.migrationsExecuted
                + " migration(s) applied, schema version " + schemaVersion);

        Broker broker = new Broker(dataSource, new AccountRepository());

        // Draft: open one customer account. Each run inserts a new row.
        long accountId = broker.createAccount(AccountType.CUSTOMER, "ISK");
        System.out.println("Created account " + accountId);
    }
}
