plugins {
    application
    checkstyle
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
    implementation(project(":engine"))

    implementation("org.openjdk.jmh:jmh-core:1.37")
    // Generates the measuring code around each @Benchmark method at compile time.
    annotationProcessor("org.openjdk.jmh:jmh-generator-annprocess:1.37")
}

checkstyle {
    toolVersion = "14.6.0"
    configDirectory = rootProject.file("config/checkstyle")
    maxWarnings = 0
}

// Run by run.sh in a Linux container, not by build or check.
application {
    mainClass = "se.lofkvist.minibroker.benchmarks.BenchmarkRunner"
}
