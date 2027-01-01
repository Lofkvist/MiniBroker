# MiniBroker

[![build](https://github.com/Lofkvist/MiniBroker/actions/workflows/build.yml/badge.svg)](https://github.com/Lofkvist/MiniBroker/actions/workflows/build.yml)

A stock broker and exchange in Java 21 and Spring Boot. Customers trade shares through a REST API, an
in-memory engine matches the orders, and a double-entry ledger in PostgreSQL settles them. Every order is
on disk before it can trade, so a crash loses no trade. All money and shares are simulated.

## Results

<!-- Fill in from benchmarks/results/ec2-*: same server for both columns, and name the instance and disk. -->

| | One flush per order | Group commit |
|---|---|---|
| Orders per second, 64 customers | *to be measured* | *in development* |
| Mean time per order, 64 customers | *to be measured* | *in development* |

The benchmarks use JMH in a Linux container and will run on AWS. Method: [benchmarks](benchmarks/README.md).

## Design

```
HTTP ─▶ Broker ─────────▶ Sequencer ───────▶ Matching engine
        reserve funds     journal to disk    match in memory
           ▲                                       │
           └────────── settle in the ledger ◀──────┘
```

- **Memory for speed, a journal for safety.** The order book never touches the database. An append-only
  journal, replayed at startup, rebuilds it exactly.
- **One sequence for all orders.** Every order gets a number before it is matched, so a replay always
  gives the same trades.
- **Nothing is booked twice.** Each booking leaves a mark in the same database transaction, and recovery
  checks it before acting.
- **No overspending, no rounding.** Cash and shares are reserved before an order is placed, and money is
  whole öre, never floating point.
- **Tested like an attacker would.** Over 250 tests, including suites for abuse, access control and crash
  recovery. The broker's run against a real PostgreSQL.

## Run it

```bash
docker compose up --build
```

Then open http://localhost:8080/swagger-ui.html to try every endpoint.

[MIT license](LICENSE)
