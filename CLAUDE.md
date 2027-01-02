# MiniBroker

A small stock broker and exchange, built to learn Java and finance.

## Stack

- Java 21, Gradle multi-module (Kotlin DSL)
- `engine`: matching engine, journal and sequencer. Pure Java, no runtime dependencies.
- `broker`: accounts, risk checks, double-entry ledger. A Spring Boot 4.2 application (`MiniBrokerApplication`); PostgreSQL via plain JDBC, Flyway migrations run by Spring Boot at startup.
- `benchmarks`: JMH benchmarks of the engine, run only in a Linux container; what they measure and how to compare runs is in `benchmarks/README.md`.
- Tests: JUnit, Testcontainers (needs Docker running) for the broker. `@SpringBootTest` tests import `TestcontainersConfiguration` (database and journal) and share one cached application context; API tests add `@AutoConfigureMockMvc` and log in through `ApiAuth` (registers a customer, fetches tokens; the operator's for `POST /instruments`).

## Commands

- Build and run all tests: `./gradlew build` (includes Checkstyle)
- Style only: `./gradlew checkstyleMain checkstyleTest`; rules in `config/checkstyle/checkstyle.xml`
- One module: `./gradlew :engine:test`, `./gradlew :broker:test`
- Local database: `docker compose up -d postgres` (Postgres on host port 5433)
- Everything in containers: `docker compose up --build` (the broker image from `Dockerfile`, on port 8080; the journal in the `journal` volume)
- Run the application: `./gradlew :broker:bootRun` (port 8080, Swagger UI at `/swagger-ui.html`; the journal is `broker/data/journal.bin`). Settings in `broker/src/main/resources/application.properties`, overridable by `MINIBROKER_*` environment variables. The JWT secret and operator password there are local defaults; the operator logs in as `operator`.
- Benchmarks: `benchmarks/run.sh <label>` (about 20 minutes, results in `benchmarks/results/`); `--quick` only checks that they work
- After a build, confirm tests actually ran: test result XML in `*/build/test-results/test/` must show `skipped="0"`.

## Rules

- Never edit an applied Flyway migration (`V*__*.sql`), not even comments: Flyway checksums them. Add a new migration instead.
- Money is `long` in öre; quantities are `long` in shares. No floating point.
- Work directly on `main`. Commit and push only when asked, after a passing build.
- Comments in files are professional and minimal: why, invariants, formats, contracts. No tutorial comments.

## Conventions

Errors
- `IllegalArgumentException`: the caller's request is rejected (bad input, unknown account, insufficient funds). The message is safe to show the customer.
- `IllegalStateException`: a broken invariant or a bug (a row that must exist is missing, a stopped sequencer).
- `IOException`: journal I/O. A failed append stops the sequencer until restart. Input the journal or engine cannot take (a string over 65,535 bytes, a duplicate order id) is an `IllegalArgumentException` checked before anything is written: no sequence number, and the sequencer keeps running.
- `SQLException`: let it propagate; CHECK and UNIQUE constraints are part of the validation.
- Over HTTP (`ApiExceptionHandler`, RFC 9457 problem details): `IllegalArgumentException` is 400 with its message; a unique violation is 409 and other constraint violations 400, with fixed texts; `IOException` is 503; `IllegalStateException` and other database errors are 500 with a fixed text, logged in full. A failed login is 401 `Invalid username or password`; the security filters answer a missing or bad token with 401 `A valid bearer token is required` and a wrong role or someone else's account with 403 `Access denied` (`ProblemResponses`).
- Messages: sentence case, no trailing period, include the offending value. Patterns:
  - Lookup: `No order with id 7`, `No instrument with symbol VOLV-B`
  - Rule: `Quantity must be positive, was 0`, `Cost must not be negative, was -5`
  - Wrong kind or state: `Only CUSTOMER accounts can place orders, not BROKER`
  - Shortfall: `Insufficient funds: order needs 1050 öre, spendable is 1000 öre`
- A request for another account's order gets the same message as a missing one, so ids of other accounts are not revealed. Likewise another user's account and a missing one both get 403 `Access denied`.

Limits (so no sum can overflow a `long` or BIGINT, and no string can break the journal or a URL)
- Orders: price at most 10^9 öre (`OrderRequest.MAX_PRICE`), quantity at most 10^9, `clientOrderId` at most 64 characters.
- Deposits at most 10^10 öre per request: each one is also taken from the shared EXTERNAL account. Transfers in and out: quantity at most 10^9; transfers in, cost at most 10^18 öre.
- Usernames: 3 to 32 characters of `a-z`, `0-9`, `.`, `_` and `-`. Passwords: 12 to 72 bytes in UTF-8 (BCrypt reads at most 72).
- Symbols: at most 32 characters of `A-Z`, `0-9`, `.` and `-`, starting with a letter or digit.
- JSON numbers with a fraction are rejected (`accept-float-as-int=false`), never rounded.
- Clients open only CUSTOMER accounts (`Broker.openCustomerAccount`), owned by the user of the token; EXTERNAL and BROKER accounts have no owner (`createAccount`). Registration always gives a CUSTOMER; the one OPERATOR is saved at startup from `minibroker.operator.password`.

Comments
- `//` comments only. Say why, invariants, units, formats and contracts (who owns the transaction, what may be null); not what the next line does.
- Update or delete a comment when the code it describes changes.
- Tests: a class comment says what is shared between tests; `// ---- Section ---...` markers group tests; a short comment explains a non-obvious number.
- Attack tests (`EngineAbuseTest`, `AbuseApiTest`, `DestructiveAbuseApiTest`, `SecurityApiTest`, `LockOrderTest`) state the safe behaviour, so a failure is a weakness. A test that leaves the sequencer stopped or the EXTERNAL account unusable goes in `DestructiveAbuseApiTest`, which gets a fresh context per test.

Code
- SQL lives in repositories; `Broker`, `Reconciler`, `Users` and `AccountAccess` own connections and transactions.
- Beans are declared explicitly with `@Bean` methods in `BrokerConfiguration`, and the security beans in `security.SecurityConfiguration`, not by annotating classes for scanning. Startup recovery (replay, then reconcile) runs while the beans are created, so it finishes before the HTTP port opens.
- The exception: controllers (`@RestController`) and `ApiExceptionHandler` (`@RestControllerAdvice`) in `broker.api` are found by component scanning. Controllers only translate HTTP to `Broker` calls; validation and rules stay in `Broker` and `Users`.
- Security: stateless HS256 JWTs (`sub` the user id, `role` CUSTOMER or OPERATOR, valid 3600 s), checked by the resource server filter. Access rules live in `SecurityConfiguration`, not on controller methods: every path under `/accounts/{accountId}` passes `AccountAccess.owns`, so a new account endpoint is covered without an annotation.
- JSON request and response types are small records nested in their controller, so the HTTP format does not depend on internal classes. Money in JSON is öre, as everywhere.
- Library versions come from Spring Boot's BOM; declare dependencies without a version unless Boot does not manage them.
- Every multi-step write: `setAutoCommit(false)`, then `commit()`, or `rollback()` and rethrow on `SQLException | RuntimeException`.
- A booking step that crash recovery must not repeat leaves a visible mark in the same transaction (trade row, stored sequence, CANCELLED, REJECTED); `Reconciler` checks the mark before acting.
- A transaction that changes two accounts (a trade booking, a withdrawal) first locks both, lowest id first (`AccountRepository.lockAccounts`), before touching any other row, so such transactions on the same accounts queue instead of deadlocking.
- A transaction that checks spendable shares and then removes them without an order (a transfer out) reads the position with `PositionRepository.lockByAccountIdAndSymbol`, so a second one waits and sees the new quantity. EXTERNAL has no positions row, so only the customer's position is locked.
- Group commit: callers of `Sequencer` queue their input and wait; its one thread takes all that is waiting (at most `MAX_GROUP`), journals it as one group with one flush, then processes it in sequence order. The journal checksums a group as a whole, so a crash keeps all of it or none. `Sequencer.close()` comes before closing the journal.
- Only the `Sequencer` calls the engine's `processOrder` and `cancel`, except `Replay` at startup. Reads (`bestAsk`, `bestBid`, `snapshot`) go to `MatchingEngine` directly: its methods are `synchronized`, so a read never sees a match half done.
- Lines at most 120 characters; imports in groups `java`, `javax`, `io`, `org`, `com`, `se` (statics first), sorted, a blank line between groups, unused ones removed. Checkstyle enforces these and fails the build.
- Domain values that mirror a table row are records (`Account`, `OrderRow`, ...); `Order` is mutable because the engine fills it.

## Working with the user

- The user is learning Java and finance. Explain one concept at a time, in plain language, without comparisons to other languages.
- The user writes some core logic themselves, and leaves some to Claude. "Check" means review and explain; do not edit their files unless asked.
- Do exactly what is asked. Offer extras in one line.
- When the user is stuck on a Java API, show the actual few lines for the current step with a short comment per line.

## Roadmap

Step 4: sequencer, journal, replay

- [x] Journal: `JournalRecord`, `JournalWriter`, `JournalReader` (torn-tail truncation, CRC32, sequence check)
- [x] `Sequencer`: sequence numbers, journal before processing, stop after a failed write
- [x] Feeding the engine: one thread reading a queue, since group commit (step 9)
- [x] Wire `Broker` through the `Sequencer`; store `orders.sequence`; journal at `data/journal.bin`
- [x] Replay at startup, then reconcile the database with the engine (`Replay`, `Reconciler`)
- [x] Trade ids always start at 1, since replay rebuilds every trade (`MatchingEngine` has no `firstTradeId`)

Step 5: Spring Boot REST API

- [x] Spring Boot 4.2.1 in the broker build (starters: webmvc, jdbc, flyway; Flyway 12.11 from Boot's BOM)
- [x] `MiniBrokerApplication` and `BrokerConfiguration`: Spring creates the beans `Main` built by hand; startup recovery before the port opens
- [x] Endpoints, part 1: `POST /instruments`, `POST /accounts`, `POST /accounts/{id}/deposits`, `POST /accounts/{id}/transfers-in`
- [x] Endpoints, part 2: `POST /accounts/{id}/orders`, `DELETE /accounts/{id}/orders/{orderId}`
- [x] Endpoints, part 3: `GET /accounts/{id}` (cash, positions), `GET /accounts/{id}/orders`, `GET /accounts/{id}/orders/{orderId}`, `GET /instruments/{symbol}`
- [x] Endpoints, part 4: `GET /instruments/{symbol}/book` (price levels from `MatchingEngine.snapshot`)
- [x] Errors to HTTP: `ApiExceptionHandler`, problem details
- [x] API tests with MockMvc for every endpoint

Step 6: money and shares out

- [x] `POST /accounts/{id}/withdrawals`: cash back to the bank; only spendable cash can leave
- [x] `POST /accounts/{id}/transfers-out`: shares to another broker; only spendable shares can leave

Step 7: presentable

- [x] Checkstyle in the build: line length, imports, braces
- [x] CI: GitHub Actions runs `./gradlew build` on every push; badge in the README
- [x] springdoc-openapi: Swagger UI listing every endpoint
- [x] Dockerfile; `compose.yaml` starts Postgres and the broker with one command

Step 8: authentication with Spring Security

- [x] Customers log in once and get a JWT, then reach only their own accounts and orders
- [x] An operator role for creating instruments
- [x] Swagger UI's Authorize button for the bearer token

Step 9: the performance story (durable and fast)

- [ ] Measure first: JMH for the engine, the journal and the whole chain; latency percentiles (p50, p99, p99.9) with HdrHistogram; on Linux, since `force()` on macOS does not always reach the disk
- [ ] Load test over HTTP with many simulated users, security included
- [x] Group commit in the journal: one fsync for every order waiting, each order still on disk before it is matched
- [ ] Measure again; before and after numbers in the README
- Decided against: a second thread that matches while the first flushes. Matching a group of 64 takes about 0.01 ms, the flush 2.9 ms, so it would gain under 1 %.

Step 10: operations

- [ ] Spring Boot Actuator: health check and metrics

Step 11: README, last, once the features are in

- [ ] What it is, architecture diagram, how to run, curl examples, design decisions, performance numbers, how it was built

Later

- Market maker bot: its own CUSTOMER account and login, quotes bids and asks around a reference price through
  the REST API, so a visitor's order trades; no shortcuts into the engine
- Rate limits per client
- Market surveillance: wash trades, spoofing
- Kafka between engine and broker
- Snapshots of the books, so replay starts from the latest snapshot; the trade id counter then comes from the snapshot
