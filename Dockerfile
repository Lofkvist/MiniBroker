# The broker as a container image, built in two stages so the final image holds only a
# Java runtime and the application jar, not the JDK, Gradle or the source code.
# Build and run with the database: docker compose up --build

# ---- Stage 1: build the jar -------------------------------------------------------
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
# The cache mount keeps Gradle's downloads between builds; it is not part of the image.
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew :broker:bootJar --no-daemon \
    && cp broker/build/libs/broker.jar /broker.jar

# ---- Stage 2: run it --------------------------------------------------------------
FROM eclipse-temurin:21-jre
# Not root: a process that is broken into gets no more rights than it needs.
RUN useradd --system --uid 1001 broker \
    && mkdir /data && chown broker /data
USER broker
WORKDIR /app
COPY --from=build /broker.jar broker.jar

# The journal lives in /data, which compose mounts as a volume so it survives restarts.
ENV MINIBROKER_JOURNAL=/data/journal.bin
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "broker.jar"]
