# ccsa: Claude Session Analyzer

ccsa parses Claude Code session JSONL files (`~/.claude/projects/**/*.jsonl`) deterministically,
with no LLM involved, and computes structured extracts from them (files changed, commands run,
errors, token usage, tasks, tool-pattern statistics…). See [PRD.md](PRD.md) for the full spec.

## Modules

| Module | Role |
| --- | --- |
| `ccsa-core` | Framework-free library: parser, session model, extractors, pattern matcher, digest (no Spring) |
| `ccsa-store` | H2 schema (Flyway), ingest writer, grid query translator (jOOQ) |
| `ccsa-server` | Spring Boot REST API, watcher, jobs, hosts the web UI (port 7878) |
| `ccsa-cli` | picocli command line (`ccsa index`, `extract`, `digest`, `drift`, …) |
| `ccsa-hook` | Bash side-effect capture hook (phase 4) |
| `ccsa-web` | Angular + AG Grid Community UI (phase 3) |
| `ccsa-fixtures` | Redacted session corpus and golden outputs, published as a test-jar |

Java packages follow `ccsa.<module>` (for example `ccsa.core`, `ccsa.store`).

## Build

Requirements: a full JDK 21+ (with `javac`, not just a JRE). Maven is provided by the wrapper
(Maven 3.9.11).

```bash
export JAVA_HOME=/path/to/jdk-21
./mvnw verify
```

`verify` compiles with [Error Prone](https://errorprone.info/) and runs `spotless:check`.
Formatting uses google-java-format (Google style); fix violations with:

```bash
./mvnw spotless:apply
```

## Performance benchmarks

```bash
bash ccsa-bench/perf.sh                                  # 5 GB, 1M tool calls (about 20 GB of disk)
bash ccsa-bench/perf.sh --size 100MB --tool-calls 20000  # quick run
```

The script generates a deterministic synthetic `~/.claude` tree from the fixture corpus, times a
cold `ccsa index` and the grid queries (both with `-Xmx1g`), and writes `results.json` to
`ccsa-bench/target/perf` (override with `CCSA_PERF_WORK`). It exits 3 when a limit of
`ccsa-bench/perf-thresholds.json` is exceeded. The nightly job is `.github/workflows/perf.yml`.

## Work tracking

Tasks are tracked as beads in `.beads/` with the `bead` CLI (bead-rs): `bead list --ready`.
