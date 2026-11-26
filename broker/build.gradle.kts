// The broker: accounts, risk checks and the ledger in PostgreSQL.
plugins {
    application // a module with a main() that can be run with ./gradlew :broker:run
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral() // where libraries are downloaded from (Java's PyPI)
}

dependencies {
    implementation(project(":engine")) // our own engine module

    implementation("org.postgresql:postgresql:42.7.15") // JDBC driver: lets Java talk to Postgres
    implementation("org.flywaydb:flyway-core:13.13.0") // runs the migrations in resources/db/migration
    implementation("org.flywaydb:flyway-database-postgresql:13.13.0") // Flyway's Postgres support
}

application {
    mainClass = "se.lofkvist.minibroker.broker.Main"
}
