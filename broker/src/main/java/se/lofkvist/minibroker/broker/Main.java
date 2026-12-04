package se.lofkvist.minibroker.broker;

import java.util.Objects;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

public class Main {
    public static void main(String[] args) {
        // Database settings from the environment, defaulting to the Docker Compose
        // database.
        String dbUrl = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_URL"),
                "jdbc:postgresql://localhost:5433/minibroker");
        String dbUser = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_USER"), "minibroker");
        String dbPassword = Objects.requireNonNullElse(System.getenv("MINIBROKER_DB_PASSWORD"), "minibroker");

        // Apply any pending migrations from src/main/resources/db/migration before
        // anything else runs.
        MigrateResult result = Flyway.configure()
                .dataSource(dbUrl, dbUser, dbPassword)
                .load()
                .migrate();
        // targetSchemaVersion is only set when something was migrated; otherwise the
        // version is unchanged.
        String schemaVersion = Objects.requireNonNullElse(result.targetSchemaVersion,
                result.initialSchemaVersion);
        System.out.println("Flyway: " + result.migrationsExecuted
                + " migration(s) applied, schema version " + schemaVersion);
    }
}
