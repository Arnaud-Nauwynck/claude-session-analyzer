# Parser performance

## Benchmarks

`ccsa-bench` holds JMH benchmarks for `ccsa.core.parse.SessionFileParser`. The module is not
shipped; it only produces `benchmarks.jar`.

The input is built from the redacted corpus (`ccsa-fixtures`): its newline-terminated `.jsonl`
files are concatenated, in sorted order and repeated, into one file of about 200 MiB (209.95 MB
here). It is generated once per trial, outside the timed section.

Two variants:

- `steadyState`: throughput mode, 3 warm-up and 5 measured iterations of 5 s, 2 forks (JIT warm).
- `cold`: single-shot mode, no warm-up, 5 forks, so each measurement runs in a fresh JVM.

## Run

```sh
mvn -pl ccsa-bench -am package
java -jar ccsa-bench/target/benchmarks.jar
```

JMH prints ops/s for `steadyState` and s/op for `cold`. Convert to MB/s:

- steady state: MB/s = ops/s x input MB (the trial prints the input size)
- cold: MB/s = input MB / s/op

## Baseline

Machine: 16 logical CPUs, 125 GB RAM, Linux 6.8. Input: 209.95 MB.

CI runs on JDK 21 (`.github/workflows/ci.yml`), so JDK 21 is the reference:

| JDK | Benchmark | JMH score | Error | MB/s |
|---|---|---|---|---|
| 21.0.12.1 | `steadyState` (throughput) | 1.894 ops/s | ±0.100 | about 398 (378 to 418) |
| 21.0.12.1 | `cold` (single shot) | 1.138 s/op | ±0.053 | about 185 (176 to 193) |
| 25.0.4.1 | `steadyState` | 2.027 ops/s | ±0.009 | about 426 |
| 25.0.4.1 | `cold` | 0.913 s/op | ±0.067 | about 230 (214 to 248) |

All are above the 50 MB/s target. These numbers are from this development machine, not from a
dedicated reference machine.

Both are above the 50 MB/s target, so no profiling is needed yet. The measured path is
`SessionFileParser.parse` with a counting sink: it includes JSON decoding and the typed mapping,
and it does not include `Entry.toJson()`.

# Ingest and grid performance (gate G3)

`bash ccsa-bench/perf.sh` runs it; the nightly job is `.github/workflows/perf.yml`. Limits are in
`ccsa-bench/perf-thresholds.json`.

## Baseline (2026-12-22, commit 67536a8)

Same machine as above, JDK 21.0.12.1, `-Xmx1g` for `ccsa index` and the server. The machine was not
idle (other builds could run at the same time), so treat the timings as approximate.

Corpus (seed 42): 5.00 GB, 1,000,781 tool calls, 5,949 sessions, 7,609 files.

| Ingest | Measured | Limit |
|---|---|---|
| Cold index time | 3508 s (1.4 MB/s) | 180 s |
| Database size / raw | 112% (5.59 GB) | 10% |
| Failed sessions / out of memory | none | heap 1 GB |

The compressed archive (0.70 GB) is not part of the database size. Pattern re-match (4 patterns)
took 30.7 s.

| Grid query | p50 ms | p95 ms |
|---|---:|---:|
| e03-first-page | 13 | 31 |
| e03-sort-ts | 14361 | 14655 |
| e03-sort-latency | timed out (60 s) | |
| e03-filter-tool | 8108 | 8368 |
| e03-filter-errors | 4281 | 4475 |
| e03-filter-path | 7315 | 7963 |
| e03-filter-date-number | 32202 | 32202 |
| e03-deep-page | 15616 | 15739 |
| e03-deepest-page | 18930 | 19369 |
| stats-by-pattern | 45715 | 45715 |
| stats-by-project-week | 46459 | 46459 |
| stats-one-tool | 43194 | 43194 |

The limit is 300 ms; only `e03-first-page` meets it. Cases slower than the 60 s per-case budget have
few samples, so their p95 is close to a single measurement. G3 is not met.
