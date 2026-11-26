// The matching engine: pure Java, no dependencies at all (no database, no frameworks).
plugins {
    `java-library` // a module that other modules can depend on
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}
