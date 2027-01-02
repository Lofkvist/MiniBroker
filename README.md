# MiniBroker

[![build](https://github.com/Lofkvist/MiniBroker/actions/workflows/build.yml/badge.svg)](https://github.com/Lofkvist/MiniBroker/actions/workflows/build.yml)

A stock broker and exchange in Java 21 and Spring Boot. Customers trade shares through a REST API, an
in-memory engine matches the orders, and a double-entry ledger in PostgreSQL settles them. Every order is
on disk before it can trade, so a crash loses no trade. All money and shares are simulated.

## Results

**47 times more orders per second, with every order still on disk before it trades.**

| 64 customers sending at once | One flush per order | Group commit |
|---|---|---|
| Orders per second | 348 | **16,317** |
| Mean time per order | 181 ms | **3.8 ms** |
| Slowest 1 % take at least | 5.6 s | **7.0 ms** |

Benchmarks showed that an order spent almost all its time waiting for the disk: one flush takes 2.9 ms,
matching less than 0.001 ms. Now all waiting orders share one flush. A lone customer has nobody to share with
and gets the same speed as before (345 orders per second against 348).

Mean of three runs per version, in turns on one AWS `c7i-flex.large` with a gp3 disk. This is the exchange
core, without HTTP and PostgreSQL. [Method](benchmarks/README.md) and [raw data](benchmarks/results).

## Design

```
HTTP ─▶ Broker ─────────▶ Sequencer ───────▶ Matching engine
        reserve funds     journal to disk    match in memory
           ▲                                       │
           └────────── settle in the ledger ◀──────┘
```

- **One flush for many orders.** One thread takes every waiting order, writes them to the journal as a group,
  flushes once and then matches them. The busier it gets, the larger the groups.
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
