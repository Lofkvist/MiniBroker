# MiniBroker

[![build](https://github.com/Lofkvist/MiniBroker/actions/workflows/build.yml/badge.svg)](https://github.com/Lofkvist/MiniBroker/actions/workflows/build.yml)

A stock broker and exchange in Java 21 and Spring Boot. Customers deposit cash, place orders and trade
shares through a REST API. Orders are matched by an in-memory matching engine and settled in a
double-entry ledger in PostgreSQL. Every order is written to a journal before it is matched, so the
system recovers its exact state after a crash.

> **Demo system.** All money and shares are simulated. Deposits stand in for transfers from a bank or
> payment provider; the ledger books them against an account that represents the bank, as a real broker
> would.

## Features

- **Matching engine**: price-time priority; LIMIT, MARKET, IOC and FOK orders; one order book per instrument.
- **Durability**: an append-only journal with CRC32 checksums and sequence numbers. At startup, replay
  rebuilds the order books and a reconciler books anything the database missed.
- **Double-entry ledger**: every movement of cash or shares is a balanced transaction. Cash and shares
  are reserved when an order is placed, so a customer can never spend more than they have.
- **Accounts**: deposits, withdrawals, and securities transfers in and out.
- **Security**: registration and login with JWT (Spring Security). Customers reach only their own accounts;
  an operator role lists new instruments.
- **Correctness under concurrency**: a fixed lock order prevents deadlocks; idempotent orders through
  `clientOrderId`.

## Architecture

```
HTTP ─▶ Broker ─────────────▶ Sequencer ─────────▶ MatchingEngine
        validate, reserve     journal, then         match against
        (PostgreSQL)          sequence number       the order book
           ▲                                             │
           └──────────── book trades in the ledger ◀─────┘
```

- `engine`: matching engine, journal and sequencer. Plain Java with no dependencies.
- `broker`: Spring Boot application with the REST API, accounts, risk checks and ledger. Plain JDBC and
  Flyway migrations.

## Tech stack

Java 21 · Spring Boot 4 · Spring Security (JWT) · PostgreSQL · Flyway · Gradle · JUnit 5 ·
Testcontainers · Docker · GitHub Actions · OpenAPI / Swagger UI

## Running it

Requires Docker.

```bash
docker compose up --build
```

Open the API in Swagger UI at http://localhost:8080/swagger-ui.html. Register a user with `POST /users`,
get a token from `POST /auth/token`, and paste it into **Authorize**.

Run the tests (Docker must be running for Testcontainers):

```bash
./gradlew build
```

## Example

A customer buys 10 shares at 250 kr. Amounts are in öre; every request after login carries
`Authorization: Bearer <token>`.

```
POST /users                {"username": "alice", "password": "correct-horse-battery"}
POST /auth/token           {"username": "alice", "password": "correct-horse-battery"}
                           → {"token": "eyJhbGci...", "tokenType": "Bearer", "expiresIn": 3600}
POST /accounts             {"type": "CUSTOMER", "label": "ISK"}              → {"accountId": 3}
POST /accounts/3/deposits  {"amount": 1000000, "externalReference": "bank-1"}
POST /accounts/3/orders    {"clientOrderId": "o-1", "symbol": "VOLV-B", "side": "BUY",
                            "orderType": "LIMIT", "price": 25000, "quantity": 10}

GET  /instruments/VOLV-B/book
                           → {"symbol": "VOLV-B", "bids": [{"price": 25000, "quantity": 10}], "asks": []}
```

Instruments are listed by the operator (`POST /instruments`). Swagger UI shows every endpoint and can
send these requests for you.

## Design decisions

- **Journal before matching.** An order is on disk before it can trade, so no trade is ever lost.
- **Money as `long` in öre.** No floating point anywhere, and every limit is chosen so no sum can overflow.
- **Plain JDBC instead of an ORM.** Every query and transaction boundary is explicit, which matters for
  locking and crash recovery.
- **Crash-safe booking.** Each booking step leaves a mark in the same transaction, so recovery never
  books anything twice.
- **Tested as an attacker would.** Over 250 tests, including dedicated suites for abuse, broken input and
  access control, run against a real PostgreSQL in Testcontainers.

## Roadmap

- Performance: latency benchmarks (JMH, HdrHistogram), HTTP load tests, group commit in the journal
- Operations: health checks and metrics with Spring Boot Actuator
- Market maker: a bot that quotes buy and sell orders through the public API, so orders find a counterparty
- Market surveillance: detection of wash trades and spoofing

## License

MIT, see [LICENSE](LICENSE).
