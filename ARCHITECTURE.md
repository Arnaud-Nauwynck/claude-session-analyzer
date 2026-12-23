# ccsa Architecture

This document explains how Claude Session Analyzer (ccsa) is built: its modules, the concepts
the code is organised around, how data flows from `~/.claude` to the browser, and how the
pieces are deployed. It describes the code as it is at this commit. The product spec is
[PRD.md](PRD.md); user-facing setup is in [README.md](README.md) and
[GETTING-STARTED.md](GETTING-STARTED.md).

Contents:

1. [Principles](#1-principles)
2. [Modules](#2-modules)
3. [Concepts and glossary](#3-concepts-and-glossary)
4. [Data sources](#4-data-sources)
5. [Core library (`ccsa-core`)](#5-core-library-ccsa-core)
6. [Extracts](#6-extracts)
7. [Patterns (E17)](#7-patterns-e17)
8. [File access and directory rollup (E18)](#8-file-access-and-directory-rollup-e18)
9. [Store (`ccsa-store`)](#9-store-ccsa-store)
10. [Indexing pipeline](#10-indexing-pipeline)
11. [Server (`ccsa-server`)](#11-server-ccsa-server)
12. [Grid query contract](#12-grid-query-contract)
13. [Web UI (`ccsa-web`)](#13-web-ui-ccsa-web)
14. [Capture hook (`ccsa-hook`)](#14-capture-hook-ccsa-hook)
15. [Command line (`ccsa-cli`)](#15-command-line-ccsa-cli)
16. [Build, packaging and deployment](#16-build-packaging-and-deployment)
17. [Testing, benchmarks and drift](#17-testing-benchmarks-and-drift)
18. [Security](#18-security)
19. [Invariants](#19-invariants)

---

## 1. Principles

| Principle | Consequence in the code |
| --- | --- |
| **Deterministic, no LLM** | Same input bytes give byte-identical output. Ordering is stable and there are no wall-clock values in extract output; the clock is fixed per run (`ExtractContext`). |
| **Read-only on `~/.claude`** | ccsa never writes to the Claude Code directory. Its own state lives under `$CCSA_HOME` (default `~/.ccsa`). |
| **Framework-free core** | `ccsa-core` has no Spring, no JDBC. Its only runtime dependencies are Jackson, RE2/J and Jayway JsonPath. |
| **One-way data flow** | `~/.claude` → core → store → server → UI. The UI only reads through the REST API. |
| **Lossless references** | Every extract row carries `sessionId`, `entryUuid` and, where relevant, `toolUseId`, so the UI can jump back to the raw JSONL entry. |
| **Schema drift is expected** | Unknown entry types and fields are kept raw and reported in a drift report, never silently dropped. |
| **Thin shells** | The server, the CLI and the hook are thin layers over the same core and store. |

---

## 2. Modules

Maven multi-module build, Java 21. Packages are `ccsa.<module>`.

| Module | Role | Main stack |
| --- | --- | --- |
| `ccsa-core` | Parser, session model, extractors, pattern matcher, file rules, digest renderer, drift scanner, capture reader | Java 21, Jackson, RE2/J, Jayway JsonPath |
| `ccsa-store` | H2 database access, Flyway migrations, indexer, ingest writer, grid query translator, file watcher, saved views, jobs | jOOQ, Flyway, H2 2.x (file mode), HikariCP |
| `ccsa-server` | Spring Boot REST API, security filter, jobs endpoints, static hosting of the web build, export | Spring Boot, springdoc-openapi, Micrometer, Apache POI |
| `ccsa-cli` | Headless commands: `index`, `sessions`, `extract`, `digest`, `patterns`, `drift`, `hooks`, `db` | picocli |
| `ccsa-hook` | Claude Code hook that records files changed by Bash calls | Java, GraalVM native image |
| `ccsa-web` | Single-page UI | Angular (standalone components, signals), AG Grid Community, AG Charts Community |
| `ccsa-fixtures` | Redacted session corpus and golden outputs, published as a test-jar | Java, test resources |
| `ccsa-bench` | Parser and grid benchmarks, synthetic corpus generator | Java, `perf.sh` |

```mermaid
graph LR
  subgraph Shells["Thin shells"]
    SRV["ccsa-server Spring Boot, REST, static UI"]
    CLI["ccsa-cli picocli"]
    HOOK["ccsa-hook native binary"]
    WEB["ccsa-web Angular + AG Grid"]
  end
  STORE["ccsa-store indexer, ingest, jOOQ, H2"]
  CORE["ccsa-core parser, model, extractors, patterns, file rules"]
  FIX["ccsa-fixtures test-jar"]
  BENCH["ccsa-bench"]

  SRV --> STORE
  CLI --> STORE
  CLI --> CORE
  STORE --> CORE
  HOOK --> CORE
  SRV -. serves build of .-> WEB
  WEB -- "HTTP /api/v1" --> SRV
  FIX -. test data .-> CORE
  FIX -. test data .-> STORE
  BENCH --> STORE
```

Dependency rules:

- `ccsa-core` depends on nothing in the project. It can be embedded in another JVM tool.
- `ccsa-store` depends on `ccsa-core`.
- `ccsa-server` and `ccsa-cli` depend on `ccsa-store` (and therefore on `ccsa-core`).
- `ccsa-web` does not know Java: its API client is generated from the server's OpenAPI document.

---

## 3. Concepts and glossary

| Term | Meaning |
| --- | --- |
| **Session** | One Claude Code conversation, stored as a main JSONL file plus optional subagent files and an optional resumed predecessor. Identified by `sessionId`. |
| **Session file** | A JSONL file on disk. The main file is `projects/<enc>/<sessionId>.jsonl`; subagent files are `projects/<enc>/<sessionId>/subagents/agent-<agentId>.jsonl`. |
| **Entry** | One line of a session file: user, assistant, system, summary, or unknown. Each has a `uuid` and a `parentUuid`. |
| **Content block** | An element of `message.content[]`: `text`, `thinking`, `tool_use`, `tool_result`, `image`, or unknown. |
| **Assistant turn** | All assistant entries that share one `message.id`. One API response is written as several lines, so usage is counted once per turn. |
| **Tool call** | A `tool_use` block paired with its `tool_result` by `tool_use_id`. Has a status (ok, error, interrupted, orphan) and a latency. |
| **Agent** | The main conversation or a subagent (`agentId`). Subagent rows are tagged with their agent. |
| **Predecessor** | The session a resumed session continues from. Its earlier entries are re-copied into the new file and deduplicated by `uuid`. |
| **Extract** | A pure, named computation over a parsed session that yields rows of one record type (E01…E18). Each is an `Extractor`. |
| **Row** | One output record of an extract, a Java `record`. Its components become DB columns, JSON fields and grid columns. |
| **Digest** | The fact digest (E14): a compact Markdown or JSON handoff built from other extracts. |
| **Pattern** | A user-defined rule that classifies tool calls (E17), for example "maven tests" = `Bash(mvn*test*)`. |
| **Pattern set** | The compiled, ordered collection of enabled patterns used for matching. |
| **Match mode** | `first` (default: a call counts for the highest-priority pattern only) or `all`. |
| **File event** | One access to one path by one tool call, of kind `scanned`, `read`, `written` or `deleted` (E18). |
| **Access confidence** | `exact` (from a structured tool input or result) or `heuristic` (parsed from a Bash command). |
| **File rule** | A user-defined rule that extends a tool pattern with an access kind and a source of paths (E18). |
| **Path / path closure** | Normalised path records. A closure lets counters roll up to every parent directory. |
| **Directory rollup** | Per-directory counters (`dir_stat`, `dir_total`) recomputed for changed directories (`dir_dirty`). |
| **Capture** | Records written by the hook: which files each Bash call changed, which the transcript does not show. |
| **Archive** | A zstd-compressed copy of each indexed session file, kept after Claude Code deletes the original. |
| **Drift** | A difference between the transcript format seen and the one ccsa knows: unknown types or fields, per Claude Code version. |
| **Ingest run** | One execution of the indexer, recorded with counts, skipped lines, drift count and duration. |
| **Job** | A long-running background task (re-index, re-match) with progress, observable over SSE. |
| **Saved view** | A named grid state (columns, filters, sort) stored on the server. |
| **Secondary source** | Data outside session files: `plans/`, `todos/`, `projects/*/memory/`, `file-history/`, `history.jsonl`. |

---

## 4. Data sources

```mermaid
graph TD
  subgraph CC["CLAUDE_CONFIG_DIR or ~/.claude (read-only)"]
    P["projects/encoded-cwd/sessionId.jsonl primary input"]
    SA["projects/enc/sessionId/subagents/agent-id.jsonl"]
    MEM["projects/enc/memory/MEMORY.md + topics"]
    PL["plans/*.md"]
    TD["todos/sessionId-agent-id.json"]
    FH["file-history/sessionId/"]
    HI["history.jsonl"]
  end
  subgraph CCSA["CCSA_HOME or ~/.ccsa (read-write)"]
    DB[("H2 database db/ccsa")]
    AR["archive/sessionId.jsonl.zst"]
    CAP["capture/sessionId.jsonl from ccsa-hook"]
    EXC["capture/exclude"]
  end
  P --> IDX["Indexer"]
  SA --> IDX
  MEM --> IDX
  PL --> IDX
  TD --> IDX
  FH --> IDX
  HI --> IDX
  CAP --> IDX
  IDX --> DB
  IDX --> AR
```

Notes:

- The encoded project directory is the working directory with `/` replaced by `-`. This is lossy, so the real `cwd` is read from the entries.
- A session's `cwd`, not its directory name, decides the project shown in the UI.
- The archive lets history survive Claude Code's own cleanup of old transcripts.

---

## 5. Core library (`ccsa-core`)

`ccsa-core` works in three layers.

```mermaid
graph TD
  subgraph L1["Layer 1: streaming parser"]
    SFP["SessionFileParser Jackson streaming, from byte offset"]
    EP["EntryParser / EntryJson"]
    ENT["Entry sealed hierarchy UserEntry, AssistantEntry, SystemEntry, SummaryEntry, UnknownEntry"]
    BLK["ContentBlock sealed hierarchy TextBlock, ThinkingBlock, ToolUseBlock, ToolResultBlock, ImageBlock, UnknownBlock"]
    SFP --> EP --> ENT
    ENT --> BLK
  end
  subgraph L2["Layer 2: session assembly"]
    SA2["SessionAssembler dedup by uuid, parentUuid tree, main chain, sidechains, forks"]
    TC["ToolCalls pairs tool_use with tool_result"]
    AT["AssistantTurns groups by message.id, usage once"]
    S["Session"]
    SA2 --> TC --> S
    SA2 --> AT --> S
  end
  subgraph L3["Layer 3: extractor SPI"]
    EX["ExtractorR interface id(), rowType(), extract(session, ctx)"]
    REG["ExtractorRegistry ServiceLoader"]
    EXS["E01 … E18 implementations"]
    REG --> EXS
    EX -.-> EXS
  end
  SFP -- "ParseResult + DriftReport" --> SA2
  S --> EX
  PS["PatternSet (E17)"] --> EX
  CTX["ExtractContext repo roots, PatternSet, FileRules, fixed clock, settings"] --> EX
```

### Layer 1: parser

- `SessionFileParser` streams the file with Jackson `JsonParser`. Reading can start at a byte offset, which supports incremental tailing.
- Each entry keeps its raw `ObjectNode`, so anything not mapped stays available.
- Each entry carries `(file, lineNo, byteOffset)` in `SourcePos`.
- Lines that are truncated (a session still being written, or a crash) are skipped, logged and counted.
- `DriftScanner` and `KnownSchema` compare what was seen against the known field set for each Claude Code `version`.

### Layer 2: assembly

`SessionAssembler` merges the main file, its subagent files and any resumed predecessor. It:

1. deduplicates entries by `uuid` across files;
2. builds the `parentUuid` tree and marks the main chain, sidechains and forks (`PredecessorResolver`);
3. pairs each `tool_use` with its `tool_result` into a `ToolCall` (`status`, `latency`, `agentId`);
4. groups assistant entries by `message.id` into `AssistantTurn`, taking usage once.

Conversation order comes from the `parentUuid` tree, not from file order.

### Layer 3: extractor SPI

```java
public interface Extractor<R extends Record> {
    String id();                        // "E04"
    Class<R> rowType();                 // drives the DB schema and grid column definitions
    Stream<R> extract(Session s, ExtractContext ctx);
}
```

- Extractors are discovered with `ServiceLoader` (`META-INF/services/ccsa.core.extract.Extractor`), so a third-party jar can add one.
- `RowSchema` reflects over the record components. One definition yields the DB column, the JSON field, the API schema and the AG Grid `colDef`.
- `ExtractContext` carries the repo-root resolver, the `PatternSet`, the file rules, settings and the fixed clock.

---

## 6. Extracts

The MVP catalog. Each extract is a pure function of a parsed session.

| ID | Extract | Derived from | Priority |
| --- | --- | --- | --- |
| E01 | Session summary | All entries | MVP |
| E02 | Token usage | Usage per assistant turn | MVP |
| E03 | Tool-call ledger | `tool_use` + `tool_result` | MVP |
| E04 | Modified files | Edit, MultiEdit, Write, NotebookEdit | MVP |
| E05 | Files read | Read, Grep, Glob targets | MVP |
| E06 | Bash ledger | Bash calls, with heuristic write targets | MVP |
| E07 | Errors and interrupts | `is_error`, API errors, user interrupts | MVP |
| E08 | User prompts | User entries that are not tool results | MVP |
| E09 | Task timeline | TodoWrite / TaskCreate / TaskUpdate, `todos/` | P1 |
| E10 | Subagent tree | Agent/Task calls plus subagent files | P1 |
| E11 | Plans | ExitPlanMode input, `plans/*.md` | P1 |
| E12 | Compaction events | Compact-boundary and summary entries | P1 |
| E13 | Context growth | Per-turn context tokens and delta | P1 |
| E14 | Fact digest | Built from E01, E04, E06, E07, E08, E09, E11 | P1 |
| E15 | Bash side-effect files | Hook capture log | P2 |
| E16 | Full-text search | Prompts, assistant text, commands | P2 |
| E17 | Tool patterns and statistics | Tool calls × user patterns (section 7) | MVP |
| E18 | File access and directory rollup | Tool calls touching files (section 8) | MVP |

Rules every extract follows:

- **Deterministic**: stable ordering, no wall-clock values, byte-identical output for identical input.
- **Traceable**: `sessionId` and `entryUuid` on every row; `toolUseId` where relevant.
- **Agent-aware**: subagent rows are included and tagged with `agentId`.
- **Paths**: stored absolute and repo-relative. The repo root is the nearest `.git` above `cwd`, resolved once per session (`CachingRepoRootResolver`).
- **Thinking blocks**: counted, never shown by default.

Extract-to-table mapping is in section 9.

---

## 7. Patterns (E17)

A pattern names a set of tool calls. Statistics are then computed per pattern.

```mermaid
flowchart LR
  YAML["builtin-patterns.yaml + user patterns (DB, YAML import)"] --> LIB["PatternLibrary / PatternFileLoader"]
  LIB --> COMP["PatternCompiler"]
  COMP --> PS["PatternSet compiled, ordered"]
  TC["ToolCall name, input, result"] --> M["PatternMatcher mode: first | all"]
  PS --> M
  M --> MATCH["tool_call_match (tool_call_id, pattern_id, version)"]
  MATCH --> STATS["pattern_stat_day and SQL views"]
  STATS --> API["/stats/patterns/query"]
```

Key points:

- **Syntax**: `rule` (Claude Code permission style, `Tool(specifier)` with `*` and `**`), `glob`, `regex`, or `jsonpath`. Rule and glob compile to anchored regular expressions (RE2/J). JSONPath is evaluated in Java on the stored `input`.
- **Field**: the input field the matcher targets, with a default per tool (`command` for Bash, `file_path` for Edit, `pattern` for Grep).
- **Result filter**: `ok`, `error`, or any.
- **Priority**: decides the winner in `first` mode. Unmatched calls fall into the implicit `(unclassified)` bucket.
- **Evaluation at ingest**: matches for a session's new tool calls are written during indexing.
- **Re-evaluation on change**: editing a pattern bumps its `version` and runs a re-match job over stored tool calls. The raw JSONL is not re-parsed.
- **Preview**: an unsaved pattern is run against the last 10k tool calls and returns a count plus 50 sample rows.
- **Built-in pack**: `ccsa-core/src/main/resources/ccsa/builtin-patterns.yaml` (git, maven/gradle, npm, docker, kubectl, file edits by language, MCP by prefix). Seeding is tracked in `pattern_seeded`, which records which built-in patterns have already been seeded into the database.

Statistics per pattern (calls, sessions, error rate, interrupted, latency p50/p95, output bytes, attributed tokens, retries, first/last seen) are groupable by pattern, group, tool, project, session, model, agent and day or week.

---

## 8. File access and directory rollup (E18)

Every tool call that touches files yields one **file event** per path.

| Kind | Meaning | Exact detection | Bash heuristic |
| --- | --- | --- | --- |
| `scanned` | Appeared in a search or listing, not opened | Grep, Glob, LS results | `grep -l/-r`, `rg`, `find`, `ls`, `git ls-files` |
| `read` | Content loaded | Read, NotebookRead | `cat`, `head`, `tail`, `sed -n`, `jq`, `diff` |
| `written` | Created or modified | Edit, MultiEdit, Write, NotebookEdit | `sed -i`, redirects, `tee`, `cp`/`mv` target, `touch`, `git apply` |
| `deleted` | Removed | none | `rm`, `git rm`, `mv` source |

Flow:

```mermaid
flowchart TD
  TC["ToolCall"] --> KIND{"tool name"}
  KIND -- "Read / Edit / Write / Grep / Glob / NotebookEdit" --> EXACT["exact rules (built-in)"]
  KIND -- "Bash" --> SH["ShellCommandParser split pipelines, tokenize, track cd"]
  SH --> HEUR["heuristic rules"]
  FR["FileRules user rules (file_rule table)"] --> EXACT
  FR --> HEUR
  CAP["Capture log (ccsa-hook, E15)"] --> EV
  EXACT --> EV["file_event kind, source, confidence"]
  HEUR --> EV
  EV --> PATH["path + path_closure every ancestor directory"]
  PATH --> DS["dir_stat / dir_total counters per directory"]
  DS -. "changed directories" .-> DD["dir_dirty"]
```

- **Source** is `tool`, `bash-heuristic` or `hook`. **Confidence** is `exact` or `heuristic`. The UI shows heuristic counts separately and can exclude them.
- **Directory rollup**: a path's counters are added to every ancestor through `path_closure`. Only directories marked in `dir_dirty` are recomputed after an ingest run.
- **File rules** extend the built-in rules. Each rule has a pattern, a `kind`, a `from` (`input` JSONPath, `command-args`, or `output`), an optional parser for output (`lines`, `grep-prefix`, `regex`) and a path filter. `FileRuleRematch` re-evaluates events when a rule changes.
- **E04** and **E05** are filtered views of E18.

---

## 9. Store (`ccsa-store`)

### Database

- H2 2.x in **file mode**: `jdbc:h2:file:~/.ccsa/db/ccsa;AUTO_SERVER=TRUE;WRITE_DELAY=0`.
- `WRITE_DELAY=0` so a killed process does not leave part of a transaction in the file.
- `AUTO_SERVER=TRUE`: the CLI and the server can open the same file. The first process serves the others over loopback TCP.
- MVStore engine. One writer thread performs ingest; reads run concurrently.
- HikariCP pool. Schema is managed by Flyway (`ccsa-store/src/main/resources/db/migration`, `V1` to `V20`).
- Access is via jOOQ with the H2 dialect. SQL is never built from raw request strings.

### Main tables

```mermaid
erDiagram
  PROJECT ||--o{ SESSION : contains
  SESSION ||--o{ SESSION_FILE : "stored from"
  SESSION ||--o{ AGENT : "has agents"
  SESSION ||--o{ ASSISTANT_TURN : has
  SESSION ||--o{ TOOL_CALL : has
  SESSION ||--o{ PROMPT : has
  SESSION ||--o{ TASK_EVENT : has
  SESSION ||--o{ PLAN : has
  SESSION ||--o{ COMPACTION : has
  SESSION ||--o{ ERROR_EVENT : has
  SESSION ||--o{ FILE_EVENT : has
  SESSION ||--o{ CAPTURE_FILE : "captured from"
  AGENT ||--o{ TOOL_CALL : makes
  TOOL_CALL ||--o| BASH_CMD : "is a Bash call"
  TOOL_CALL ||--o{ BASH_SIDE_EFFECT : "changed files"
  TOOL_CALL ||--o{ TOOL_CALL_MATCH : "matches"
  PATTERN ||--o{ TOOL_CALL_MATCH : "matched by"
  PATTERN }o--|| PATTERN_GROUP : "grouped in"
  PATTERN ||--o{ PATTERN_STAT_DAY : aggregates
  PATH ||--o{ PATH_CLOSURE : "ancestors"
  PATH ||--o{ FILE_EVENT : "accessed in"
  PATH ||--o{ DIR_STAT : counters
  FILE_RULE ||--o{ FILE_EVENT : "produced"
  INGEST_RUN ||--o{ SESSION_FILE : "indexed in"
```

| Table group | Tables | Notes |
| --- | --- | --- |
| Identity | `project`, `session`, `session_file`, `agent` | `session_file(path, size, mtime, last_offset, head_hash, archived_path)` drives change detection |
| Turns and calls | `assistant_turn`, `tool_call`, `tool_call_sequence` (order of calls in a session, used by pattern statistics), `bash_cmd` | `tool_call.input` is JSON; result bodies are **not** stored (only size and an error head); full bodies are re-read from the JSONL or archive via `SourcePos` |
| Content | `prompt`, `assistant_text`, `task_event`, `plan`, `plan_file_archive`, `compaction`, `error_event` | `assistant_text` and `prompt` feed the full-text index |
| Files | `path`, `path_closure`, `file_event`, `file_rule`, `dir_stat`, `dir_total`, `dir_dirty`, `bash_side_effect`, `capture_file` | E15 and E18 |
| Patterns | `pattern`, `pattern_group`, `pattern_seeded`, `tool_call_match`, `pattern_stat_day` | `pattern_stat_day` is a daily rollup refreshed after ingest |
| Search | full-text index tables (`V15`, `V16`) | H2 `FT_*` functions |
| Operations | `ingest_run`, `job`, `app_setting`, `saved_view` | |

Why bodies are not stored: keeping tool results out of the database holds it near 30% of the raw corpus size after compaction (measured 30.7% on a 100 MB corpus). The limit is 35%. See [docs/perf.md](docs/perf.md).

### Writers and readers

- `IngestWriter` is the **only writer** of session data. It writes one session per transaction and batches up to 32 sessions per chunk.
- `Indexer` orchestrates reading and writing. `SessionWatcher` triggers re-indexing.
- Read paths: `SessionQuery`, `TimelineQuery`, `SearchQuery`, `FileQuery`, `PatternStatsQuery`, `PatternStore` / `PatternCatalog`, `FileRuleStore`, `SavedViewStore`, `GridQueryTranslator`.
- `Archive` writes `archive/<sessionId>.jsonl.zst`. `BodyReader` reads a tool result body back by source position, from the live file or the archive.

---

## 10. Indexing pipeline

### Steps (`Indexer.index`)

1. **Discover**: walk `projects/**` and the subagent directories. Read the capture log of each session if present.
2. **Change detection** against `session_file`: path, size, mtime, head hash (first 4 KiB). A session is unchanged only if every file matches and no row lacks a file. Anything else makes the session dirty.
3. **Parse, assemble and extract** every dirty session on a virtual thread, bounded by a semaphore (default: number of processors). The whole session is re-parsed. Assembly needs every entry (uuid dedup, tree, subagent links), so a resumable parse would not save much.
4. **Resolve predecessors** through the database, not by reading other files.
5. **Write** each chunk in one transaction on the single writer thread (`IngestWriter`). Rows of the session are replaced, so the run is idempotent.
6. **Match patterns** for the session's new tool calls and **apply file rules**.
7. **Archive** the indexed files (optional, default on).
8. **Record** one `ingest_run` row with counts, skipped lines and the merged drift report.

A failing session is reported in the run's errors and does not stop the others. Its `session_file` rows are left unchanged, so the next run retries it.

```mermaid
sequenceDiagram
  autonumber
  participant Trig as Trigger (CLI, POST /index/run, watcher)
  participant IDX as Indexer
  participant FS as ~/.claude (read-only)
  participant CORE as ccsa-core
  participant W as IngestWriter (single thread)
  participant DB as H2
  participant ARC as Archive

  Trig->>IDX: index()
  IDX->>DB: read session_file rows
  IDX->>FS: discover files, stat, head hash
  IDX->>IDX: pick dirty sessions
  par for each dirty session (virtual threads, bounded)
    IDX->>CORE: parse main + subagent files
    CORE-->>IDX: ParseResult + DriftReport
    IDX->>CORE: assemble Session
    IDX->>CORE: run extractors (E01..E18) with PatternSet, FileRules
    CORE-->>IDX: rows per extract
  end
  IDX->>W: chunk of sessions
  W->>DB: BEGIN; replace rows per session; update session_file; COMMIT
  W->>ARC: copy file to .jsonl.zst
  IDX->>DB: insert ingest_run (counts, drift)
  IDX-->>Trig: Report (sessions, files, errors)
```

### Watching

`SessionWatcher` has two modes:

- **NATIVE**: a `WatchService` on the config directory and every project directory.
- **POLLING**: size and mtime of every session file are compared at an interval. Used where native events are unreliable (macOS fallback in the PRD).

Events are debounced to 1 s per file. A session still being written is re-indexed as it grows.

---

## 11. Server (`ccsa-server`)

### Startup

- `Launcher` is the jar's `main`. With no arguments, or only `--name=value` options, it starts `Server`. Otherwise the arguments go to the picocli command line.
- `Server` is a Spring Boot application on Java 21 with virtual threads enabled.
- `StoreConfiguration` opens the database. `PatternConfiguration` loads built-in and user patterns and fails fast on invalid ones (`PatternFailureAnalyzer`).
- Bind address is `127.0.0.1:7878` by default.

### Layers

```mermaid
flowchart TB
  subgraph HTTP["HTTP layer"]
    SEC["BearerTokenFilter required when bound to non-loopback"]
    CTRL["Controllers under /api/v1 Session, Project, Extract, Pattern, PatternStats, File, FileRule, FileHistory, Search, PromptHistory, Index, Job, View, Settings"]
    ERR["ApiExceptionHandler RFC 9457 Problem Details"]
    STATIC["WebConfig serves the Angular build"]
  end
  subgraph SVC["Service layer"]
    ES["ExtractService / ExtractCatalog"]
    PS2["PatternService"]
    RS["ReindexService"]
    JS["JobService"]
    RED["RedactionService RevealPolicy"]
    EXP["RowWriter CSV / JSON / XLSX (POI SXSSF)"]
  end
  subgraph ST["ccsa-store"]
    Q["Queries, GridQueryTranslator"]
    IX["Indexer, SessionWatcher"]
    DBX[("H2")]
  end
  SEC --> CTRL
  CTRL --> ES
  CTRL --> PS2
  CTRL --> RS
  CTRL --> JS
  CTRL --> RED
  CTRL --> EXP
  ES --> Q
  PS2 --> Q
  RS --> IX
  Q --> DBX
  IX --> DBX
  RED -. masks secrets .-> CTRL
```

- **Controllers** are thin: they validate the request, call a service or store, and return DTOs. Every cross-session grid endpoint takes the AG Grid request body.
- **Redaction**: `RedactionService` and `SecretRules` (in core) mask secrets in shown text. `RevealPolicy` decides when an unmasked value may be shown.
- **Jobs**: long operations (re-index, re-match of patterns) run as `Job`s with state and progress. `JobController` exposes `GET /jobs/{id}` and an SSE stream.
- **OpenAPI**: springdoc publishes `/v3/api-docs`. The Angular client is generated from it into `ccsa-web/src/app/api`.

### Endpoints (`/api/v1`, selection)

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/projects` | Projects with counts and last activity |
| POST | `/sessions/query` | Session grid (E01) |
| GET | `/sessions/{id}` | Session header and per-extract counts |
| GET | `/sessions/{id}/timeline` | Ordered main chain, paged by cursor |
| GET | `/sessions/{id}/extracts/{extractId}` | All rows of one extract for one session (capped at 50k) |
| GET | `/sessions/{id}/entries/{uuid}` | Raw JSON of one entry |
| GET | `/sessions/{id}/digest?format=md\|json` | Fact digest (E14) |
| POST | `/extracts/{extractId}/query` | Any extract, across sessions |
| GET | `/extracts/{extractId}/schema` | Column definitions from the record |
| GET | `/extracts/{extractId}/values/{col}?q=` | Distinct values for the multi-select filter (top 1,000) |
| GET | `/extracts/{extractId}/export?format=csv\|xlsx\|json` | Streaming export with the same filters |
| GET/POST/PUT/DELETE | `/patterns`, `/patterns/{id}` | Pattern CRUD; PUT bumps `version` and starts a re-match job |
| POST | `/patterns/preview` | Unsaved pattern: count and 50 sample calls |
| POST / GET | `/patterns/import`, `/patterns/export` | YAML |
| POST | `/stats/patterns/query?groupBy=…` | Pattern statistics, one flat row per group |
| GET | `/stats/patterns/{id}/series?bucket=day\|week` | Time series |
| POST | `/files/tree`, POST `/files/query`, GET `/files/{pathId}/summary`, POST `/files/{pathId}/messages/query`, GET `/files/{pathId}/series`, GET `/files/{pathId}/sessions` | File tree, focus page and per-path events (E18) |
| GET/PUT/DELETE | `/file-rules/{id}`, POST `/file-rules/preview` | File access rules |
| GET | `/index/runs`, GET `/index/runs/{id}/drift` | Ingest history and drift per run |
| GET | `/search?q=` | Full-text search (E16) |
| POST | `/index/run`, GET `/index/status` | Trigger and observe indexing |
| GET | `/jobs/{id}` (and SSE `/jobs/{id}/events`) | Job progress |
| GET/PUT/DELETE | `/views`, `/views/{id}` | Saved grid views |

---

## 12. Grid query contract

Every grid is an AG Grid infinite-row request, posted as JSON:

```json
{
  "startRow": 0, "endRow": 100,
  "sortModel": [{"colId": "errorRate", "sort": "desc"}],
  "filterModel": {
    "project": {"filterType": "multi", "values": ["ccsa"]},
    "ts":      {"filterType": "date", "type": "inRange", "dateFrom": "2026-12-01", "dateTo": "2026-12-20"}
  }
}
```

Response: `{ "rows": [...], "lastRow": 1234 }`. `lastRow` is `-1` while the count is still being computed.

```mermaid
sequenceDiagram
  participant UI as AG Grid (infinite model)
  participant API as Controller
  participant GT as GridQueryTranslator
  participant DB as H2

  UI->>API: POST /extracts/E03/query {startRow, endRow, sortModel, filterModel}
  API->>GT: translate(request, RowSchema of E03)
  GT->>GT: whitelist colIds against RowSchema
  GT->>GT: map filters to jOOQ conditions
  GT-->>API: select page SQL + count SQL (no raw strings)
  API->>DB: page query (ORDER BY, LIMIT/OFFSET or keyset)
  API->>DB: COUNT(*) (cached per filter hash, 30 s)
  DB-->>API: rows, total
  API-->>UI: {rows, lastRow}
```

Rules:

- Unknown `colId` or `groupBy` values are rejected with 400.
- Filter types: `text`, `number`, `date` (including combined conditions), `multi` (value list, ccsa's own type).
- Grouping is not AG Grid Enterprise. Instead, `groupBy` on `/stats/patterns/query` (and similar views) runs `GROUP BY` with declared aggregations and returns flat rows. The UI drills down by adding the group keys as filters.
- Deep pages use keyset pagination internally.

---

## 13. Web UI (`ccsa-web`)

- Angular standalone components with signals. Routes are in `src/app/app.routes.ts`.
- AG Grid Community and AG Charts Community only. Enterprise features are replaced: server-side grouping, custom set filter (`IFilterAngularComp`), inline SVG sparklines, server XLSX export.
- Styling: Bootstrap first; shared custom classes in `src/styles.css` using `--ccsa-*` theme properties (`src/app/theme/palette.ts`).

```mermaid
flowchart LR
  subgraph Routes
    R1["/projects"]
    R2["/sessions"]
    R3["/projects/:id/files /files/:pathId"]
    R4["/extracts/:extractId"]
    R5["/patterns"]
    R6["/stats/patterns"]
    R7["/search"]
    R8["/index"]
  end
  subgraph Pages
    P1["projects"]
    P2["sessions + session detail (timeline, files, commands, tool calls, errors, tasks, subagents, plans, tokens, digest)"]
    P3["file tree + focus page"]
    P4["extract explorer"]
    P5["pattern list + editor + preview"]
    P6["pattern stats + drill-down + charts"]
    P7["search"]
    P8["index status + drift + jobs"]
  end
  R1 --> P1
  R2 --> P2
  R3 --> P3
  R4 --> P4
  R5 --> P5
  R6 --> P6
  R7 --> P7
  R8 --> P8
  API["api/ (generated OpenAPI client)"] --- P1
  API --- P2
  API --- P3
  API --- P4
  API --- P5
  API --- P6
  API --- P7
  API --- P8
  AUTH["auth/ (token prompt, localStorage)"] --- API
```

- Cross-session grids use the **infinite** row model; per-session tabs use the **client-side** row model.
- Column state is saved per grid in `localStorage`.
- The token prompt (`auth/`) appears when the server answers 401; the token is kept until the user forgets it.

---

## 14. Capture hook (`ccsa-hook`)

Claude Code does not record the file side effects of Bash commands in the transcript. The hook fills that gap (extract E15, and the `hook` source of E18).

```mermaid
sequenceDiagram
  autonumber
  participant CC as Claude Code
  participant HK as ccsa-hook (native)
  participant GIT as git status / file scan
  participant CAP as ~/.ccsa/capture

  CC->>HK: SessionStart (JSON on stdin)
  HK->>GIT: snapshot baseline
  HK->>CAP: state/<sessionId>/ baseline
  CC->>HK: PreToolUse Bash
  HK->>GIT: snapshot before
  Note over CC: Bash command runs
  CC->>HK: PostToolUse Bash (or PostToolUseFailure)
  HK->>GIT: snapshot after, diff
  HK->>CAP: append change lines (one per path) + timing line
  CC->>HK: SessionEnd
  HK->>GIT: net change since baseline
  HK->>CAP: append session-change line
  Note over HK: always exit 0, no stdout
```

- Capture log `capture/<sessionId>.jsonl` has three line kinds: `change`, `timing`, `session-change`. `CaptureReader` (core) skips a last line without newline, since it may still be written.
- `capture/exclude` lists glob patterns to ignore, relative to the repository root.
- Errors go to `capture/hook.log`. The hook never blocks Claude Code: it always exits 0.
- Installation is done by the CLI: `ccsa hooks install [--user|--project] [--hook <path>] [--dry-run]`. It merges into `settings.json` (or `.claude/settings.local.json`), keeps other settings, and first writes a `.ccsa-backup-<timestamp>` copy. `ccsa hooks uninstall` removes the entries.

Known limits: gitignored paths are unseen in a git repo; writes outside the working directory are excluded; outside git, `.git` and `node_modules` are skipped and at most 20,000 files are compared; background commands are only seen in the session net change; parallel commands may be credited with each other's writes; each Bash call costs two `git status`.

---

## 15. Command line (`ccsa-cli`)

picocli front end over the same store and core.

| Command | Purpose |
| --- | --- |
| `index` | Incremental index (`--rebuild` drops derived tables first) |
| `sessions` | List sessions with filters |
| `extract <E..> <sessionId>` | Print an extract as CSV or JSON |
| `digest <sessionId>` | Fact digest as Markdown or JSON |
| `patterns` | Test, list, import and export patterns (`RunPatterns`) |
| `drift` | Drift report |
| `hooks install` / `uninstall` | Register or remove the capture hook |
| `db compact` / `db backup` | Maintenance of the H2 file |

`CliContext` opens the store once per invocation. Logging is restricted to warnings and errors on stderr (`ccsa-cli-logback.xml`).

---

## 16. Build, packaging and deployment

```mermaid
flowchart LR
  subgraph Build["./mvnw verify"]
    EP["Error Prone compile checks"]
    SP["spotless:check google-java-format"]
    TST["unit + integration tests"]
    FMP["frontend-maven-plugin npm ci, npm run build"]
    COPY["copy ccsa-web/dist into ccsa-server static resources"]
    JAR["ccsa-server/target/ccsa.jar (Spring Boot repackage)"]
    NAT["ccsa-hook native image (profile -Pnative, GraalVM)"]
  end
  FMP --> COPY --> JAR
  EP --> TST
  SP --> TST
  JAR --> IMG["Dockerfile image ccsa"]
  NAT --> HOOKBIN["ccsa-hook/target/ccsa-hook"]
```

- **One artifact**: `ccsa.jar` contains the server, the UI and the CLI. `java -jar ccsa.jar` starts the server; `java -jar ccsa.jar index` runs a command.
- **Docker**: `Dockerfile` with fully qualified base images. Session data is mounted read-only from `~/.claude`; `~/.ccsa` is mounted read-write. Works with Docker or rootless Podman (`--userns=keep-id`).
- **Native hook**: built with GraalVM for fast startup, since Claude Code runs it on every Bash call.

### CI (`.github/workflows`)

| Workflow | Purpose |
| --- | --- |
| `ci.yml` | `./mvnw -B verify` on push and PR; package; Playwright end-to-end tests of the UI |
| `drift-watch.yml` | Nightly job testing the parser against the latest Claude Code |
| `perf.yml` | Nightly synthetic benchmark with thresholds (`ccsa-bench/perf-thresholds.json`, exit code 3 on breach) |

---

## 17. Testing, benchmarks and drift

- **Golden tests**: `ccsa-fixtures/src/test/resources/golden/<extract>` holds expected outputs for a redacted corpus (`corpus/`). Extract output must match byte-for-byte.
- **Corpus**: real sessions, redacted by `ccsa-fixtures` (`RedactMain`, `Redactor`), plus synthetic sessions for resumed and forked cases.
- **Unit tests** per module; **integration tests** in `ccsa-server` and `ccsa-store`.
- **Round-trip check**: lines parsed without data loss (target 100%).
- **Benchmarks**: `ccsa-bench/perf.sh` generates a synthetic `~/.claude` tree, times a cold index and grid queries, and writes `results.json`. Targets: parse ≥ 50 MB/s; initial index of 5 GB ≤ 3 min; incremental re-index ≤ 2 s; grid p95 ≤ 300 ms on 1M rows. See [docs/perf.md](docs/perf.md).
- **Drift watch**: `docs/drift-watch.md` describes the nightly comparison against the latest Claude Code release.

---

## 18. Security

- **Read-only** access to session data; ccsa never writes into the Claude Code directory.
- **Loopback by default**: `127.0.0.1`. Binding to any other address requires the bearer token (`CCSA_TOKEN`, or the generated token in the startup log). `BearerTokenFilter` enforces it.
- **No outbound calls**: ccsa makes no network requests and performs no LLM calls.
- **Secrets**: `SecretRules` and `SecretMasker` (core) mask secrets in displayed text; `RedactionProperties` configures the rules; `RevealPolicy` gates showing unmasked content.
- **SQL safety**: columns and sort/group keys are whitelisted from the row schema; no SQL is built from raw strings.
- **Errors**: Problem Details (RFC 9457) with no stack traces to clients.
- **Hook safety**: it never fails Claude Code (exit 0, no stdout) and writes only under `$CCSA_HOME`.

---

## 19. Invariants

These hold across the code and are the first things to check when changing it.

1. **Same bytes in, same bytes out** for every extract and digest.
2. **Usage is counted once per `message.id`**, never per line.
3. **Entries are deduplicated by `uuid`** across main, subagent and predecessor files.
4. **Conversation order comes from `parentUuid`**, not from file order.
5. **Unknown entries and fields are kept**, and drift is reported.
6. **Truncated lines are skipped and counted**, never fatal.
7. **Every row names its source**: `sessionId`, `entryUuid`, and `toolUseId` where relevant.
8. **A single writer** performs all database writes for session data.
9. **Tool result bodies stay out of the database**; they are read on demand by source position.
10. **Re-indexing is idempotent**: a session's rows are replaced in one transaction.
11. **Nothing is written under `~/.claude`.**
12. **The UI never queries the database directly**; it goes through the REST API.
