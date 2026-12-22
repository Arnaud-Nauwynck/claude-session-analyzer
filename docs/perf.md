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

## E03 sort indexes (bead-13r)

The grid sorts E03 by `ts`, `latencyMs` and `resultBytes`, then by `id`, and pages with OFFSET. Without
an index each page sorted the whole `tool_call` table. Migration `V7__tool_call_sort_indexes.sql`
adds one index per sort column: `(ts DESC, id ASC)`, `(latency_ms DESC, id ASC)` and
`(result_bytes DESC, id ASC)`.

Measured on a synthetic `tool_call` table of 1,000,000 rows, through `GridQueryTranslator` on H2 2.3
(JDK 21, no server process and no 1 GB heap, so not the bench setup):

| Request | Before | After |
|---|---:|---:|
| first page, unsorted | 14-25 ms | 10-19 ms |
| sort ts desc | 1054-3732 ms | 8-32 ms |
| sort latency desc | 987-1070 ms | 6-12 ms |
| filter tool = Bash, sort ts desc | 673-760 ms | 17-124 ms |
| deep page (offset 500,000), sort ts desc | 1327-1409 ms | 42-292 ms |

Filtered counts (`lastRow`) still scan the table (about 1-3 s for `filePath contains`). The grid
does not wait for them longer than the 200 ms of `GridRowCounter`, so they do not add to page
latency; they return -1 until the count is ready.

Not verified here: the full `perf.sh` run (5 GB ingest, 1 GB heap, server), so G3 is not yet
confirmed. The indexes also make ingest slower and the database larger; the database-size gate
(`dbMaxRatio`) is already exceeded in the baseline above, and the index size was not measured.

## Ingest: directory rollups once per run (bead-zxc)

`dir_stat` and `dir_total` were recomputed after every session. They are now recorded as stale in
`dir_dirty` and recomputed once at the end of the run (`V9__dir_dirty.sql`). Server-side readers see
the file tree counters only when the run ends.

`ccsa index` on a 600 MB corpus (120k tool calls, 656 sessions), `-Xmx1g`, JDK 21, same machine,
not idle. Alternating runs: 83-84 s with a refresh per session, 67-68 s with one per run (about
9 MB/s), about 20% less. The 5 GB run was not repeated. Linear
extrapolation is about 560 s or more, so the 180 s limit is still not met.

What is left, by share of writer-thread samples in the last run: commits (about 25%, `WRITE_DELAY=0`
writes each session's commit to the file), row inserts into indexed tables (25%), new `path` and
`path_closure` rows (18%) and the final rollup (14%). One thread does all database writes, and it is
busy for the whole run, so parsing faster does not help.

## Database size (bead-2of, 2026-12-22)

The 10% limit is **not met**. Measured on a 100 MB corpus (20k tool calls, 119 sessions), first
index then `SHUTDOWN COMPACT`. The 5 GB run was not repeated.

| State | Database | Share of raw |
|---|---:|---:|
| after indexing, not compacted | 501 MB | 498% |
| compacted | 32.7 MB | 32.5% |
| compacted, without the duplicate indexes (`V10`) | 30.9 MB | 30.7% |

- Most of an uncompacted file is free space. `ccsa index` compacts after a first index or
  `--rebuild`.
- `SHUTDOWN COMPACT` already compresses the pages: the same data rewritten without compression is
  63 MB, so `COMPRESS=TRUE` gains nothing after compaction.
- Tool result bodies are not stored.
- Largest tables before `V10`, by `DISK_SPACE_USED`: `tool_call` 6.0 MB, `file_event` 4.8 MB,
  `assistant_turn` 2.1 MB, `path_closure` 1.6 MB, `path` 1.6 MB, `bash_cmd` 1.4 MB. All tables
  together are about 19 MB, less than the file, so indexes are a large part of the rest.
- Reaching 10% means removing two thirds of what is left. That needs a schema redesign (for
  example integer keys instead of repeated session, entry and message ids, and tool input read
  from the source files), or a different limit.

## Decision: database size limit raised (bead-8ve, 2026-12-22)

The owner chose to raise the database size limit instead of redesigning the schema. `dbMaxRatio`
in `ccsa-bench/perf-thresholds.json` is now **0.35** (was 0.10). The PRD text about the expected
size is updated to match.

Basis: the best measured state is 30.7% of raw (compacted, with `V10`) on the 100 MB corpus. The
5 GB corpus was **not** measured for this decision: performance benchmarks are skipped for now.
Until the 5 GB run is repeated, the 35% limit is unverified at full scale.

## 5 GB run repeated (bead-zxc, 2026-12-22)

Same machine and corpus as the baseline, JDK 21.0.12.1, `-Xmx1g`, not idle. The web frontend build
was skipped (`MAVEN_ARGS="-Dskip.npm -Dskip.installnodenpm"`).

The first attempt failed: `ccsa index` ran out of heap in the end-of-run directory rollup (2.76M
file events, 2.41M paths, 5.79M closure rows). One statement for the whole tree keeps the distinct
sets of every directory in memory. The full rollup now runs in ranges of path ids. On the database
of the failed run it takes 103 s with a 1 GB heap.

| Ingest | Measured | Limit |
|---|---|---|
| Cold index time | 778.5 s (6.4 MB/s) | 180 s, **not met** |
| Database size / raw, compacted | 29.1% (1.45 GB) | 35% |

The database is 26 GB or more before compaction, so the run needs 35 GB or more of disk.

The grid limit (300 ms p95) is still exceeded by `e03-filter-path` (8.3 s),
`e03-filter-date-number` (51 s), `e03-group-tool-status` (3.9 s), `e03-deepest-page` (16 s) and the
three `stats-*` queries (30-45 s).

`perf.yml` (120 min timeout): the whole `perf.sh` run took 23.5 min here on 16 CPUs, with the corpus
already generated (generation took 35 s in the first attempt). It was not run on a GitHub runner,
which has fewer CPUs, and the free disk space there was not checked. The job fails on the
thresholds above.
