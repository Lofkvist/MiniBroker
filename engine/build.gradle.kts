// The matching engine: pure Java. No runtime dependencies at all (no database, no frameworks).
plugins {
    `java-library` // a module that other modules can depend on
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    // Test-only dependencies: used by src/test/java, never shipped with the engine itself.
    testImplementation(platform("org.junit:junit-bom:6.1.3")) // keeps all JUnit parts on the same version
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform() // tell Gradle to run tests with JUnit 5+
}
