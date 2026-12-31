# The benchmarks as a container image, on the same Java runtime image as the broker.
# Built and run by run.sh; the build context is the repository root.

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew :benchmarks:installDist --no-daemon

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 1001 benchmark \
    && mkdir /data /results && chown benchmark /data /results
USER benchmark
WORKDIR /results
COPY --from=build /src/benchmarks/build/install/benchmarks /app
ENTRYPOINT ["/app/bin/benchmarks"]
