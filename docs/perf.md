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
