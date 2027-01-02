# Benchmarks

Measures the matching engine, the journal and the sequencer with
[JMH](https://github.com/openjdk/jmh), the standard benchmark tool for Java. Everything runs in a Linux
container on the same Java runtime image as the broker.

```bash
BENCHMARK_MACHINE="<hardware>" benchmarks/run.sh <label>        # full run, about 20 minutes
benchmarks/run.sh <label> --quick                               # does it work? not a measurement
benchmarks/run.sh <label> --include Journal                     # only matching benchmarks
```

## What is measured

| Benchmark | One operation |
|---|---|
| `EngineBenchmark.placeAndCancel` | A new order rests in the book and is cancelled |
| `EngineBenchmark.placeAndTrade` | A new sell order rests, and a buy order trades with the oldest one |
| `OrderFlowBenchmark.mixedFlow` | One input from a mix: 50 % resting orders, 40 % cancels, 10 % trading orders |
| `JournalBenchmark.append` | One order written to the journal and flushed to disk |
| `JournalBenchmark.writeAndForce` | The same bytes without the journal's code: the least an append can cost |
| `JournalBenchmark.write` | The same bytes without the flush |
| `SequencerBenchmark.submit` | One order journaled and matched, with 1, 8 and 64 customers sending at once |

`SequencerBenchmark.submit` gives orders per millisecond and, as `latency`, how long each order took
including the wait for other customers. Every customer sends the next order as soon as the previous one is
done, so this is the latency at full load.

Read the latency percentiles of versions before group commit with care. Their sequencer had an unfair lock: one
customer could take it again and again while the others waited. The median then shows the lucky orders, and the
longest waits are cut off by the end of the batch of 2,000 orders, so they are at least this long. Compare means
first.

HTTP, security and PostgreSQL are not included. The order mix is synthetic, not market data.

Each benchmark checks its own work: the book keeps its size, the flow gives the expected trades, and the
journal can be read back with every order in it. A failed check stops the run and stores nothing.

## Results

Each full run is a directory `results/<date>-<label>`, never overwritten:

- `results.json`: everything JMH measured, with every iteration
- `results.csv`: one row per result, for a spreadsheet
- `environment.json`: commit, uncommitted files, machine, Linux and Java versions, load

## Comparing runs

- Compare only runs from the same machine and Docker host. A container fixes the software, not the
  processor or the disk.
- The score is a mean with a 99.9 % confidence interval. If two intervals overlap, the run does not show
  a difference.
- Leave the machine alone during a run, and plug a laptop in.
- **Docker Desktop makes the journal look faster than it is.** Its Linux is a virtual machine, and by
  default a flush there may stop at the host's or the disk's memory. On an Apple M1, a flush took 0.3 ms in the
  container and 4 ms when macOS was told to wait for the disk itself. Publish journal and sequencer
  numbers from a Linux host.
