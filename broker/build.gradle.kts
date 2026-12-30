import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    application
    checkstyle
    id("org.springframework.boot") version "4.2.1"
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
    // Spring Boot's tested set of library versions; dependencies below without a
    // version get theirs from here.
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))

    implementation(project(":engine"))

    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-security")
    // Checks and signs JWTs (Nimbus); the broker issues its own tokens, signed with HS256.
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.postgresql:postgresql")
    // Not in Spring Boot's BOM, so the version is set here: 3.x is the line for Boot 4.
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.3.1")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

checkstyle {
    toolVersion = "14.6.0"
    configDirectory = rootProject.file("config/checkstyle")
    maxWarnings = 0
}

tasks.test {
    useJUnitPlatform()
}

application {
    mainClass = "se.lofkvist.minibroker.broker.MiniBrokerApplication"
}
