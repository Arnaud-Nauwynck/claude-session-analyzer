# Claude Session Analyzer — PRD

Dec 20, 2026 · @Arnaud

## Overview

Claude Session Analyzer (ccsa) is a Java tool that parses Claude Code session JSONL files deterministically, with no LLM involved, and computes structured extracts from them. Users browse the results in an Angular + AG Grid UI backed by a Spring Boot REST server.

**Problem.** Claude Code writes every session to `~/.claude/projects/**/*.jsonl`. A long session runs to tens of MB, and 85–97% of that is tool I/O. Facts that matter (files changed, commands run, errors, token spend, task state, decisions) are buried. No maintained Java library reads this format.

**Goals**

- G1: A reusable Java library (`ccsa-core`) that parses session JSONL losslessly into a typed model and tolerates schema drift.
- G2: A pluggable catalog of deterministic extracts: files, commands, tokens, errors, tasks, subagents, plans.
- G3: Incremental indexing of all local sessions into a queryable store.
- G4: A REST API and grid UI to filter, sort, group and export extracts across sessions.
- G5: A deterministic, compact “fact digest” per session that can be re-imported as context into a new session.

**Success metrics**

| Metric | Target |
| --- | --- |
| Parse throughput (cold, single thread) | ≥ 50 MB/s |
| Initial index of 5 GB of sessions | ≤ 3 min on a laptop |
| Incremental re-index after one session update | ≤ 2 s |
| Lines parsed without data loss (round-trip check) | 100% |
| Grid query p95 (1M tool-call rows, server-side paging) | ≤ 300 ms |
| Fact digest size vs. raw session | ≤ 2% of bytes |

## Users and use cases

The primary user is a developer or platform engineer running Claude Code daily, on a single machine.

| Persona | Use case | Extracts used |
| --- | --- | --- |
| Developer | Resume work: what changed, what failed, what is left | Modified files, Bash ledger, errors, task state, fact digest |
| Developer | Hand off context to a fresh session without LLM compaction | Fact digest |
| Developer | Find the session where X was fixed | Prompt search, files, commands |
| Tech lead | Audit an agent run before merging its PR | Modified files, Bash ledger, subagent tree |
| Platform engineer | Track token spend and cache efficiency per project and model | Token usage, context growth |
| Platform engineer | Detect recurring failures (tool errors, interrupts, retries) | Errors, tool-call ledger |
| Tool builder | Embed parsing in another JVM tool (an MCP server, CI check) | `ccsa-core` library |

## Scope

Version 1 is read-only, local-first and deterministic: it reads `~/.claude` and never writes to it. Storage is an embedded H2 database in file mode, and the UI uses AG Grid Community only.

**In scope**

- Parsing session JSONL, including subagent transcripts, resumed and forked sessions, and compaction entries
- Reading `todos/`, `plans/`, `projects/*/memory/` and `file-history/` as secondary sources
- Deterministic extracts (catalog below) and a fact-digest export in Markdown and JSON
- Incremental indexing with a file watcher
- A REST API with server-side paging, sorting and filtering in the AG Grid request format
- An Angular UI: session list, session detail, cross-session extract grids, export to CSV/XLSX
- A CLI for headless use (index, query, digest)
- Phase 4: hook-based capture of Bash side effects

**Out of scope (v1)**

- Any LLM call: no summarization, classification or embeddings
- Writing, editing, rewinding or resuming sessions
- Pushing the fact digest back into Claude Code (no `SessionStart` injection); the digest is export-only
- Cloud Managed Agents sessions (`/v1/sessions`) and claude.ai chats
- Multiple machines or a team instance: ccsa indexes the local machine’s `~/.claude` only
- Cost estimates and price tables: token counts only (input, output, cache read, cache creation)
- AG Grid Enterprise features: server-side row model, row grouping, set filter, tree data, sparklines, Excel export. Equivalents are built on the server or as custom Angular components.
- A separate database server: no PostgreSQL in v1
- Other agents’ logs (Codex, Gemini CLI): the parser is specific to Claude Code

## Data sources

The session JSONL is the source of truth. The other directories under `~/.claude` (or `$CLAUDE_CONFIG_DIR`) add plans, task snapshots, memory and edit backups.

| Path | Content | Use in ccsa |
| --- | --- | --- |
| `projects/<encoded-cwd>/<sessionId>.jsonl` | One JSON entry per line: user, assistant, system, summary and other entry types | Primary input |
| `projects/<encoded-cwd>/<sessionId>/subagents/<agentId>.jsonl` | Subagent transcripts | Subagent tree, merged ledgers |
| `projects/<encoded-cwd>/memory/` | Auto memory: `MEMORY.md` index plus topic files | Shown on the project page |
| `plans/*.md` | Plan-mode output, randomly named; cleaned up on a schedule | Plans extract, matched to sessions by timestamp and content |
| `todos/<sessionId>-agent-<agentId>.json` | Latest TodoWrite snapshot | Cross-check of final task state |
| `file-history/<sessionId>/` | Backups of files before Edit/Write | Optional before/after diff |
| `history.jsonl` | Prompt history across projects | Optional prompt index |

**Entry model (fields ccsa relies on).** `type`, `uuid`, `parentUuid`, `sessionId`, `timestamp`, `cwd`, `gitBranch`, `version`, `isSidechain`, `message.role`, `message.id`, `message.model`, `message.usage`, `message.content[]`, with blocks of type `text`, `thinking`, `tool_use` (`id`, `name`, `input`) and `tool_result` (`tool_use_id`, `content`, `is_error`), plus `toolUseResult` when present.

**Parsing pitfalls (all are requirements)**

1. One API response is written as several assistant lines, one per content block, and each line repeats the same `usage` object. Aggregate tokens once per `message.id`.
2. A resumed session’s file starts by re-copying earlier entries with the same `uuid`. Deduplicate by `uuid` across files. A copied entry (one that carries the `sessionId` of another indexed session) is attributed to the session that first wrote it: the successor stores no calls or tokens for it.
3. Conversation order comes from the `parentUuid` tree, not file order. Forks and sidechains are branches.
4. The schema drifts between Claude Code versions. Unknown entry types and fields are kept raw, never dropped. A round-trip check reports drift.
5. Lines can be truncated: a session still being written, or a crash. Skip them, log them and count them.
6. Encoded project directory = cwd with `/` replaced by `-`. This is lossy, so read the real `cwd` from the entries.
7. The transcript records only the command string for Bash. Its file side effects are invisible (see Live capture).

## Extract catalog

The MVP has eight extracts. Each is a pure function of the parsed session, carries the source entry `uuid`s for traceability, and has a stable output schema shared by the API and the grid.

| ID | Extract | Derived from | Key columns | Priority |
| --- | --- | --- | --- | --- |
| E01 | Session summary | All entries | sessionId, project, cwd, gitBranch, start, end, duration, models, turns, title, CC version, isResumed, parent session | P0 MVP |
| E02 | Token usage | `message.usage` deduplicated by `message.id` | session, model, turn, input, output, cache read, cache creation | P0 MVP |
| E03 | Tool-call ledger | `tool_use` paired with `tool_result` | toolUseId, tool, input digest, status (ok/error/interrupted/orphan), result size, latency, agentId | P0 MVP |
| E04 | Modified files | Edit, MultiEdit, Write, NotebookEdit | path (absolute + repo-relative), op (create/update), edit count, failed flag, first/last ts | P0 MVP |
| E05 | Files read | Read, Grep, Glob targets | path, read count, lines requested | P0 MVP |
| E06 | Bash ledger | Bash tool calls | command, description, is\_error, output size, heuristic write targets (`sed -i`, `>`, `tee`, `mv`, `rm`, `cp`) | P0 MVP |
| E07 | Errors and interrupts | `is_error`, API error entries, user interrupts | kind, tool, message head, ts | P0 MVP |
| E08 | User prompts | User entries that are not tool results | ts, text (verbatim), length, has attachments | P0 MVP |
| E09 | Task timeline | TodoWrite / TaskCreate / TaskUpdate inputs, plus `todos/` | task, status transitions, final status | P1 |
| E10 | Subagent tree | Agent/Task tool calls plus subagent files | agentId, parent toolUseId, type, prompt head, tokens, tool count | P1 |
| E11 | Plans | ExitPlanMode input, `plans/*.md` | plan text, ts, accepted | P1 |
| E12 | Compaction events | Summary and compact-boundary entries | ts, pre/post token count, summary text | P1 |
| E13 | Context growth | Per-turn input + cache tokens | turn, ts, context tokens, delta | P1 |
| E14 | Fact digest | E01, E04, E06, E07, E08, E09, E11 | Markdown/JSON handoff, deterministic and byte-stable | P1 |
| E15 | Bash side-effect files | Hook capture log (Live capture) | path, op, toolUseId, command | P2 |
| E16 | Full-text search | Prompts, assistant text, commands | hit, session, ts, snippet | P2 |

**Rules that apply to every extract**

- Deterministic: the same input bytes always give byte-identical output (stable ordering, no wall-clock values).
- Lossless reference: every row keeps `sessionId`, `entryUuid` and, where relevant, `toolUseId`, so the UI can jump to the raw entry.
- Subagent rows are included and tagged with `agentId`. A filter lets the user include or exclude them.
- Paths are stored absolute and repo-relative. The repo root is the nearest `.git` above `cwd`, resolved once per session.
- Thinking blocks are counted but never shown by default, behind an opt-in setting.

### Tool patterns and statistics (E17, MVP)

Users define named patterns that classify tool calls, such as “maven tests” = `Bash(mvn*test*)`, and ccsa computes statistics per pattern across sessions, projects and time. This is in the MVP.

**Pattern definition**

| Field | Type | Example |
| --- | --- | --- |
| name | string, unique | `maven-test` |
| group | string, optional; patterns are grouped into a hierarchy in the UI | `build` |
| tool | glob on the tool name | `Bash`, `mcp__jira__*`, `Edit\|Write` |
| syntax | `rule` \| `glob` \| `regex` \| `jsonpath` | `rule` |
| expression | matcher applied to the input | `mvn*test*` |
| field | input field the matcher targets; a default per tool | `command` for Bash, `file_path` for Edit, `pattern` for Grep |
| resultFilter | optional: `ok` \| `error` \| any | any |
| priority | int; decides `first` match mode | 100 |
| enabled | bool | true |

- **Rule syntax** reuses Claude Code’s permission-rule style, `Tool(specifier)` with `*` and `**`: `Bash(git commit:*)`, `Edit(src/main/**/*.java)`, `WebFetch(domain:github.com)`. Users already know it.
- **Regex and JSONPath** are for advanced matches, such as `$.input.command =~ /^(mvn|gradle)\b.*\btest\b/` or `$.input.subagent_type == 'Explore'`.
- **Match modes** are set globally: `all`, where a call counts towards every matching pattern, or `first`, where it counts towards the highest-priority one only. The default is first. Unmatched calls fall into an implicit `(unclassified)` bucket, which shows what still needs a pattern.
- **Built-in pattern pack**: git, maven/gradle, npm, docker, kubectl, file edits by language, MCP servers by prefix. It is editable, and the user can disable it.
- **Import/export** as YAML, so patterns can be versioned in a repo, for example `.ccsa/patterns.yaml`.

**Statistics per pattern**

| Metric | Definition |
| --- | --- |
| calls | number of matching tool calls |
| sessions | distinct sessions with at least one match |
| error rate | `is_error` / calls |
| interrupted | calls with no result or a user interrupt |
| latency p50 / p95 | tool\_use timestamp to tool\_result timestamp |
| output bytes avg / p95 | tool\_result content size |
| attributed tokens | output tokens of the assistant message carrying the call, split evenly over its tool calls (an estimate; labelled as such) |
| retries | same pattern called again within N calls after an error (default N = 3) |
| first / last seen | timestamps |

Every metric can be grouped by pattern, pattern group, tool, project, session, model, agent (main or subagent) and day or week. Drill-down goes from pattern to the matching tool calls (E03) to the raw entry.

**Evaluation**

- Patterns compile once into a `PatternSet`. Rule/glob syntax is translated to anchored regex. JSONPath is evaluated on the stored `input` JSON.
- Matches are materialized in a `tool_call_match(tool_call_id, pattern_id)` table when a session is indexed.
- When a pattern is created, edited or deleted, only that pattern is re-evaluated over the stored tool calls, as a background job with progress. The raw JSONL is not re-parsed. Target: 1M tool calls re-matched in ≤ 10 s.
- A live preview runs the expression against the last 10k tool calls and returns the match count plus 50 sample rows before saving. The UI shows it as the user types (debounced to 300 ms).

### File access and directory rollup (E18, MVP)

Every tool call that touches files becomes one file event per path, of kind **scanned**, **read**, **written** or **deleted**. Counters roll up to every parent directory, so you can see activity for any folder from the repo root down. E04 (Modified files) and E05 (Files read) become filtered views of E18.

**Access kinds**

| Kind | Meaning | Built-in detection (exact) | Built-in detection (Bash heuristic) |
| --- | --- | --- | --- |
| scanned | Path appeared in a search or listing result, without being opened | Grep result (`files_with_matches`: one path per line; `content`: `path:line:` prefixes, with a matched-line count), Glob result list, LS | `grep -l/-r`, `rg`, `ag`, `find`, `fd`, `ls`, `git ls-files`, `git grep`: paths parsed from the tool\_result output |
| read | File content was loaded | Read (`file_path`, plus `offset`/`limit` → lines read), NotebookRead | `cat`, `head`, `tail`, `less`, `bat`, `sed -n`, `jq`, `wc`, `diff`: file arguments from the command |
| written | File was created or modified | Edit, MultiEdit, Write, NotebookEdit (lines added and removed computed from `old_string`/`new_string`) | `sed -i`, `>`/`>>` redirects, `tee`, `cp`/`mv` destination, `touch`, `patch`, `git apply`; hook capture (phase 4) |
| deleted | File was removed | — | `rm`, `git rm`, `mv` source; hook capture (phase 4) |

Each event records `source` (tool, bash-heuristic, hook) and `confidence` (exact or heuristic). The UI shows heuristic counts separately and can exclude them.

**User-defined file-access rules.** A rule extends a tool pattern (E17) with an action that says where paths come from and what kind of access they are. Detection rules are user-definable in the same way as patterns; the built-in rows above are the default rule pack.

| Field | Values | Example |
| --- | --- | --- |
| pattern | an E17 pattern (or inline rule) | `Bash(rg*)` |
| kind | scanned \| read \| written \| deleted | scanned |
| from | `input` (JSONPath to a field or array) \| `command-args` (shell-tokenized, positional or after a flag) \| `output` (tool\_result text) | `output` |
| parser (for output) | `lines` \| `grep-prefix` (`path:line:`) \| `regex` (RE2 syntax) with a `path` group | `grep-prefix` |
| filter | path glob to keep or drop | `!**/node_modules/**` |

- A Bash command that ran and failed (`Exit code N`) still gives its `written` and `deleted` events, not its reads or scans. `git apply` and `patch` name their files only for a heredoc patch, a `patch` argument, or `git apply -v` output; a patch read from a file is otherwise unknown (the hook capture records it).
- Shell commands are split into pipeline stages and tokenized (quotes, `&&`, `;`, `|`, redirects) before rules apply. `cd` inside a command updates the base directory for relative paths.
- `command-args` with a `Bash(spec)` pattern reads only the stages whose program matches the spec (and whose further words match its subcommand words): `Bash(mytool*)` on `mytool cfg/a.yaml && echo done` gives `cfg/a.yaml`, not `done`. The spec's own words (such as `commit` in `git commit:*`) are not paths. Flag values are not recognised: `-o NAME` gives `NAME` as a positional path; use a `filter` or a narrower pattern to drop them.
- Relative paths are resolved against the tool call’s `cwd`, then stored repo-relative. Paths outside the repo go under a synthetic `(external)` root; `~/.claude` paths go under `(claude)`.
- Output parsing keeps only tokens that look like paths: relative or absolute, no spaces unless quoted, and an existing path in the repo at index time or a known extension. Output truncated by Claude Code is flagged as `partial`.
- Rule changes trigger the same background re-match job as patterns.

**Counters**

| Counter | Per file | Rolled up per directory |
| --- | --- | --- |
| scanned / read / written / deleted events | count | sum over all descendants |
| distinct files scanned / read / written | — | distinct descendant files with ≥ 1 event of that kind |
| lines read | sum of `limit` (whole file when absent: file line count at index time) | sum |
| lines added / removed | from Edit diffs and Write sizes | sum |
| sessions | distinct sessions | distinct sessions touching any descendant |
| first / last access | timestamps | min / max |
| derived | read-before-write (written files that were read earlier in the same session), scanned-only (scanned but never read) | ratio per directory |

Rollup goes up to the repo root, so the root row equals the project total. Rows can be split by access source (tool only, or tool plus heuristic) and by agent (main or subagent).

**Storage**

- `path(id, project_id, rel_path, parent_id, name, depth, is_dir)`: every file and directory seen, as a tree. Missing parent directories are created on insert.
- `path_closure(ancestor_id, descendant_id, distance)`: ancestor–descendant pairs, about 10 rows per file at typical repo depth.
- `file_event(id, tool_call_id, session_id, agent_id, path_id, kind, source, confidence, lines, lines_added, lines_removed, partial, ts)`, which replaces `file_op`.
- `dir_stat(path_id, kind, events, distinct_files, sessions, lines, first_ts, last_ts)`: an unfiltered rollup, refreshed incrementally after each ingest for the default view.
- Filtered views (date range, session, branch, pattern, source) are computed at query time: `file_event ⋈ path_closure`, grouped by the children of the requested directory. Indexes on `path_closure(ancestor_id)` and `file_event(path_id, ts)`.

**API**

- `POST /files/tree?parentId=&depth=1`: children of a directory with all counters and the standard filters; an empty `parentId` returns the repo roots.
- `POST /files/query`: flat grid of files or directories (infinite model), sortable by any counter, such as hot files by writes.
- `GET /files/{pathId}/summary?scope=node|subtree`: counter tiles for the focus page.
- `POST /files/{pathId}/messages/query?kind=&scope=`: infinite grid of the tool calls that targeted the node or its subtree, one row per tool call; a call that hit several files in the subtree is one row with a file count.
- `GET /files/{pathId}/messages/{toolUseId}/context`: triggering user prompt, assistant text of the same turn, tool input, result head (first 40 lines, read on demand from the JSONL).
- `GET /files/{pathId}/series?bucket=day|week`: events per kind over time.
- `GET /files/{pathId}/sessions`: sessions that touched the subtree, with per-kind counts.
- `GET|POST|PUT|DELETE /file-rules` and `POST /file-rules/preview`: rule CRUD and preview, as for patterns.

**UI: Files screen**

- Two pages: the **file tree view** (`/projects/:id/files`) and the **focus page** for one file or directory (`/projects/:id/files/:pathId`). Both are specified under Angular client.
- To show the triggering prompt for each message, `SessionAssembler` stores on every tool call the `uuid` of the nearest preceding user prompt on its `parentUuid` chain (`tool_call.prompt_uuid`).

**Delivery.** Detection rules and the shell tokenizer go in phase 1. The `path` and `path_closure` tables, `dir_stat` and the API go in phase 2. The Files screen goes in phase 3. Hook-based exact writes and deletes are phase 4.

## Architecture

ccsa is a Maven multi-module build. One framework-free core library does all parsing and extraction, and the server, the CLI and the hook are thin shells around it.

*Diagram: One core library feeds server, CLI and UI; patterns classify tool calls (ccsa architecture · 6 modules, 2 data sources)*

Claude Code data · subagents, plans, todos, memory\
Hook capture (phase 4) · ccsa-hook: git snapshot per Bash call

Data flows one way from `~/.claude` through the core into the store. The UI only reads through the REST API. Pattern matching runs at ingest and again whenever a pattern changes.

| Module | Responsibility | Stack |
| --- | --- | --- |
| `ccsa-core` | Parser, session model, extractors, pattern matcher, digest renderer | Java 21, Jackson, RE2/J, Jayway JsonPath |
| `ccsa-store` | Schema, ingest writer, grid query translator | jOOQ, Flyway, H2 2.x (file mode), HikariCP |
| `ccsa-server` | REST API, watcher, jobs, static hosting of the web build | Spring Boot, springdoc-openapi, Micrometer |
| `ccsa-cli` | Headless index, query, digest, pattern test, hook install | picocli, optional GraalVM native image |
| `ccsa-hook` | Bash side-effect capture (phase 4) | Java, GraalVM native image |
| `ccsa-web` | UI | Angular, AG Grid Community, AG Charts Community, OpenAPI-generated client |
| `ccsa-fixtures` | Redacted session corpus and golden outputs | test-jar |

Build: `frontend-maven-plugin` builds `ccsa-web` and copies the output into the server’s static resources. The result is one runnable jar (`java -jar ccsa.jar`, default port 7878) plus a Docker image.

## Core library design

`ccsa-core` is a plain Java 21 library with no Spring dependency. Its only runtime dependency is Jackson. It works in three layers: a streaming parser, an assembled session model, and extractors that plug in through an SPI.

**Layer 1: streaming parser**

- Uses Jackson `JsonParser` (streaming) to read lines into an `Entry` sealed hierarchy: `UserEntry`, `AssistantEntry`, `SystemEntry`, `SummaryEntry`, `UnknownEntry`. Every entry keeps the raw `ObjectNode` for anything not mapped.
- Content blocks form a sealed hierarchy too: `TextBlock`, `ThinkingBlock`, `ToolUseBlock`, `ToolResultBlock`, `ImageBlock`, `UnknownBlock`.
- Reading can start at a byte offset, which is how incremental tailing works. Each entry carries `(file, lineNo, byteOffset)`.
- A `DriftReport` lists unknown entry types and fields per Claude Code `version`.

**Layer 2: session assembly**

- `SessionAssembler` merges the main file, its subagent files and any resumed predecessor. It deduplicates by `uuid`, builds the `parentUuid` tree and marks the main chain, sidechains and forks.
- It pairs `ToolUseBlock` with `ToolResultBlock` by id into `ToolCall(use, result, status, latency)`.
- It groups assistant entries by `message.id` into `AssistantTurn` and takes usage once per group.

**Layer 3: extractor SPI**

```java
public interface Extractor<R extends Record> {
    String id();                       // "E04"
    Class<R> rowType();                 // drives DB schema + API/grid column defs
    Stream<R> extract(Session s, ExtractContext ctx);
}

public sealed interface Entry permits UserEntry, AssistantEntry, SystemEntry, SummaryEntry, UnknownEntry {
    String uuid(); String parentUuid(); String sessionId();
    Instant timestamp(); SourcePos pos(); ObjectNode raw();
}

public record ToolCall(String toolUseId, String name, JsonNode input,
                       ToolResultBlock result, Status status, Duration latency,
                       String agentId, String entryUuid) {}

public interface PatternMatcher {                 // E17
    List<PatternId> match(ToolCall call);        // all or first mode
}
```

- Extractors are discovered with `ServiceLoader`, so third-party jars can add extracts.
- Rows are Java records. Their components become DB columns, JSON fields and AG Grid `colDef`s through one `RowSchema` reflection utility, so there is a single source of truth.
- `ExtractContext` carries the repo-root resolver, the `PatternSet` and the clock (fixed per run, so output is deterministic).

**CLI (`ccsa-cli`, picocli)**

- `ccsa index [--watch]`
- `ccsa sessions --project X --since 7d`
- `ccsa extract E04 <sessionId> --format csv|json`
- `ccsa digest <sessionId> > HANDOFF.md`
- `ccsa patterns test 'Bash(mvn*test*)'`
- `ccsa drift`

## Indexing and storage

Indexing is incremental per file, keyed on byte offset. Results go to an embedded H2 2.x database in file mode, accessed through jOOQ (H2 dialect) and Flyway migrations. There is no separate database server.

**H2 configuration**

- URL: `jdbc:h2:file:~/.ccsa/db/ccsa;AUTO_SERVER=TRUE;WRITE_DELAY=0`. `WRITE_DELAY=0` keeps a killed process from leaving part of a transaction in the file. With `AUTO_SERVER`, the CLI and the server can open the same file at the same time; the first process to open it serves the other over TCP on loopback.
- MVStore engine with row-level locking. One writer thread does all ingest writes; API reads run concurrently.
- Connection pool: HikariCP, 10 connections. Cache: `CACHE_SIZE` set to 256 MB by default (configurable).
- Maintenance: `ccsa db compact` runs `SHUTDOWN COMPACT` offline; `ccsa db backup` runs `BACKUP TO '~/.ccsa/backup/ccsa-<date>.zip'`.
- Large payloads stay out of the database. `tool_call.input` is stored as H2 `JSON`, but tool\_result bodies are not: only their size and an error head (512 chars) are kept, and the full body is re-read on demand from the JSONL or the archive by `SourcePos`. This keeps the database near 30% of the raw corpus size after compaction (measured 30.7% on a 100 MB corpus); the database size limit is 35% (bead-8ve, see docs/perf.md).

**Ingest pipeline**

1. Discover: walk `projects/**`, honouring `$CLAUDE_CONFIG_DIR`. Only the local machine is indexed.
2. Change detection: compare `session_file(path, size, mtime, lastOffset, headHash)` with the file. Append-only growth means parsing from `lastOffset`. A shrunk file or a changed head hash means a full re-parse of that file.
3. Parse, assemble the affected session and run the extractors, all in one transaction per session. Rows are replaced per session, which keeps it idempotent.
4. Evaluate patterns for the session’s new tool calls.
5. Watch: Java `WatchService` (on macOS, the polling fallback every 2 s), debounced to 1 s per file. A session still being written is re-indexed as it grows.
6. Archive (optional, default on): copy each indexed JSONL to `~/.ccsa/archive/<sessionId>.jsonl.zst`. Claude Code deletes old transcripts on a schedule, and the archive keeps history beyond that.

Virtual threads parse files in parallel, bounded by a semaphore (default: number of cores). Parsed sessions are queued to the single DB writer, which uses JDBC batches of 1,000 rows in one transaction per session.

**Schema (main tables)**

| Table | Grain | Notable columns |
| --- | --- | --- |
| `project` | encoded dir | cwd, repo\_root, display\_name |
| `session_file` | JSONL file | path, size, mtime, last\_offset, head\_hash, archived\_path |
| `session` | session (E01) | id, project\_id, parent\_session\_id, start\_ts, end\_ts, git\_branch, cc\_version, models\[\], turns, title |
| `agent` | main or subagent (E10) | session\_id, agent\_id, parent\_tool\_use\_id, type |
| `assistant_turn` | `message.id` (E02, E13) | model, input, output, cache\_read, cache\_creation, context\_tokens |
| `tool_call` | tool\_use (E03) | tool\_use\_id, session\_id, agent\_id, name, input jsonb, status, latency\_ms, result\_bytes, is\_error, entry\_uuid, ts |
| `file_op` | file event (E04, E05, E15) | replaced by file\_event, path and path\_closure (see E18) |
| `bash_cmd` | Bash call (E06) | tool\_call\_id, command, description, write\_targets\[\] |
| `prompt` | user prompt (E08) | session\_id, ts, text, length |
| `task_event` | task change (E09) | task\_key, status, ts |
| `plan`, `compaction`, `error_event` | E11, E12, E07 | — |
| `pattern`, `pattern_group` | user pattern (E17) | name, tool\_glob, syntax, expression, field, priority, enabled, version |
| `tool_call_match` | match (E17) | tool\_call\_id, pattern\_id, pattern\_version |
| `ingest_run` | run | started, files, entries, skipped\_lines, drift\_count, duration |

**Aggregates.** Pattern statistics are SQL views over `tool_call` ⋈ `tool_call_match`. p50 and p95 use H2’s `PERCENTILE_CONT(...) WITHIN GROUP (ORDER BY ...)`. A daily rollup table `pattern_stat_day(pattern_id, project_id, day, calls, errors, p50, p95, bytes)` is refreshed after each ingest and serves the dashboards. JSONPath patterns are evaluated in Java, not in SQL, because H2 has no JSON path queries.

**Full text.** E16 uses H2’s native full-text index (`FT_INIT`, `FT_CREATE_INDEX`, `FT_SEARCH`) on the prompt, assistant text and command tables. If ranking quality is not enough, the Lucene-backed `FullTextLucene` variant is the upgrade path.

## REST API

The server (`ccsa-server`) is Spring Boot on Java 21 with virtual threads enabled. Every cross-session grid endpoint accepts the AG Grid Community infinite-row-model request (`startRow`, `endRow`, `sortModel`, `filterModel`). Grouping and aggregation are explicit server-side views selected with a `groupBy` parameter, because Community has no row grouping. One `GridQueryTranslator` turns both into jOOQ SQL for any extract table.

**Endpoints (`/api/v1`)**

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/projects` | Projects with session count, last activity, tokens |
| POST | `/sessions/query` | Session grid (E01), grid request format |
| GET | `/sessions/{id}` | Session header plus per-extract counts |
| GET | `/sessions/{id}/timeline` | Ordered main chain: prompts, turns, tool calls (paged by cursor) |
| GET | `/sessions/{id}/extracts/{extractId}` | All rows of one extract for one session, for client-side grids (capped at 50k rows) |
| GET | `/sessions/{id}/entries/{uuid}` | Raw JSON of one entry, for drill-down |
| POST | `/extracts/{extractId}/query` | Any extract grid, across sessions, grid request format |
| GET | `/extracts/{extractId}/schema` | Column definitions generated from the row record (type, filter type, enum values, groupable flag) |
| GET | `/extracts/{extractId}/values/{col}?q=` | Distinct values (top 1,000) for the custom multi-select filter |
| GET | `/extracts/{extractId}/export?format=csv\|xlsx\|json` | Server-side streaming export honouring the same filters; XLSX via Apache POI SXSSF |
| GET | `/sessions/{id}/digest?format=md\|json` | Fact digest (E14) |
| GET / POST / PUT / DELETE | `/patterns`, `/patterns/{id}` | Pattern CRUD (E17); PUT bumps `version` and triggers a re-match job |
| POST | `/patterns/preview` | Unsaved pattern → match count + 50 sample tool calls |
| POST | `/patterns/import`, GET `/patterns/export` | YAML import/export |
| POST | `/stats/patterns/query?groupBy=pattern,project,day` | Pattern statistics as flat aggregated rows, one per group combination, grid request format; each row carries a `daily[]` array (last 30 days) for the sparkline cell |
| GET | `/stats/patterns/{id}/series?bucket=day\|week` | Time series for the charts |
| GET | `/search?q=` | Full-text search (E16) |
| POST | `/index/run`, GET `/index/status` | Trigger a re-index; progress and drift report |
| GET | `/jobs/{id}` (plus SSE `/jobs/{id}/events`) | Progress of re-index and re-match jobs |

**Grid request contract (body of every `*/query`)**

```json
{
  "startRow": 0, "endRow": 100,
  "sortModel": [{"colId": "errorRate", "sort": "desc"}],
  "filterModel": {
    "project": {"filterType": "multi", "values": ["ccsa"]},
    "tool":    {"filterType": "text", "type": "startsWith", "filter": "mcp__"},
    "ts":      {"filterType": "date", "type": "inRange", "dateFrom": "2026-12-01", "dateTo": "2026-12-20"},
    "calls":   {"filterType": "number", "type": "greaterThan", "filter": 10}
  }
}
```

The response is `{ "rows": [...], "lastRow": 1234 }`. For the extract grids, a block that is not full gives `lastRow` directly; otherwise it comes from a `COUNT(*)` cached per filter hash for 30 s, and is -1 while the count is still running, which the infinite model handles. `multi` is ccsa’s own filter type, produced by the custom multi-select filter component.

**Translator rules**

- Columns are whitelisted from `RowSchema`. Unknown `colId` or `groupBy` values are rejected with 400, and no SQL is ever built from raw strings.
- Filter types: Community `text`, `number` and `date` (including combined `AND`/`OR` conditions), regex (RE2 syntax) as a text-filter extension, and `multi` for value lists.
- `groupBy`: an ordered list of groupable columns. The server runs `GROUP BY` with the extract’s declared aggregations (sum, avg, min, max, count, p95) and returns flat rows. Opening a group in the UI is a drill-down: a new query with the group’s keys added as filters.
- Pages are read with OFFSET at every depth. Keyset pagination beyond 100k rows was dropped (decided 2026-12-24): the infinite row model asks for blocks by row number, in any sort order, and can jump to any of them, which a keyset cursor cannot serve. Deep pages can therefore be slow on a large corpus: the last benchmarked 5 GB run took 16 s for the deepest page (`docs/perf.md`).

**Cross-cutting.** OpenAPI 3 at `/v3/api-docs` generates the Angular client. Problem Details (RFC 9457) for errors. Actuator health and metrics. A bearer-token filter when bound to a non-loopback address.

## Angular client

The client (`ccsa-web`) is a standalone-component Angular app using signals and AG Grid Community only. Cross-session grids use the infinite row model; per-session tabs, which are small, use the client-side row model. Column definitions are generated from `/extracts/{id}/schema`.

**Screens**

| Screen | Content | Grid / widgets |
| --- | --- | --- |
| Projects | Projects with sessions, last activity, tokens, top patterns | Client-side grid; click opens Sessions filtered |
| Sessions | All sessions (E01) | Infinite grid: filters on project, branch, date, model; columns for tokens, files changed, errors |
| Session detail | Header (E01) and tabs: Timeline, Files (E18 tree limited to the session), Commands (E06), Tool calls (E03), Errors (E07), Tasks (E09), Subagents (E10), Plans (E11), Tokens (E02/E13), Digest (E14) | Client-side grid per tab; subagents as indented rows; timeline as a virtual-scroll list; token chart |
| File tree view | Project directory and file structure with synthetic counters per node (E18) | Lazy tree grid: names on the left, counter columns on the right |
| Focus page | One file or directory: counters, activity over time, the messages that scanned, read or wrote files in it | Counter tiles, chart, tabbed message grid with context panel, children and hot-file grids |
| Extract explorer | Any extract across sessions, chosen from a dropdown | One generic infinite grid, column state saved per extract |
| Tool patterns | Pattern list grouped by `group`, editor panel, live preview | Client-side grid with inline enable toggle; editor form; preview grid (50 rows) and match count |
| Pattern stats | Statistics per pattern (E17) | Group-by selector (chips: group, pattern, tool, project, model, agent, day) above an infinite grid of aggregated rows; breadcrumb drill-down from group to pattern to project to tool calls; SVG sparkline cell; side chart for calls and error rate over time |
| Search | Full-text hits (E16) | Infinite grid with snippet column; click jumps to the timeline entry |
| Index status | Last runs, skipped lines, drift report, running jobs | Client-side grid plus progress over SSE |

**AG Grid configuration**

- Cross-session grids: `rowModelType: 'infinite'`, one `IDatasource` that posts `startRow`, `endRow`, `sortModel` and `filterModel` to the matching `*/query` endpoint, `cacheBlockSize: 100`, `maxBlocksInCache: 50`.
- Per-session tabs: `rowModelType: 'clientSide'` with rows from `/sessions/{id}/extracts/{extractId}`, so Community filtering, sorting and quick filter work locally.
- Column state (order, width, visibility, sort, filters) is persisted per grid in `localStorage` through `getColumnState` / `applyColumnState`. Named views are saved on the server in phase 4.
- Cell renderers: path with repo-relative tooltip and copy, status chip, duration, token count, a command with a monospace cell, a link to the raw entry (opens a JSON side panel).
- Export: Community `exportDataAsCsv` for what is loaded; the server `/export` endpoint for full result sets and XLSX.
- Charts: AG Charts Community, which is free and works independently of the grid.

**Replacing Enterprise features.** Each feature Community lacks is replaced as follows.

| Enterprise feature | Replacement in ccsa |
| --- | --- |
| Server-side row model | Infinite row model + server paging, sort and filter |
| Row grouping and aggregation | Server `groupBy` views returning aggregated flat rows; drill-down by breadcrumb |
| Set filter | Custom Angular filter component (`IFilterAngularComp`) with search, backed by `/values/{col}` |
| Tree data (subagents) | Client-side rows with `depth` and `path` columns, an indent renderer and expand/collapse via the external filter |
| Sparklines | Custom cell renderer drawing an inline SVG polyline from the row’s `daily[]` |
| Excel export | Server-side XLSX export with Apache POI |
| Master/detail | A side panel showing the selected row’s detail |

**File tree view** (`/projects/:id/files`)

The main page of a project. The left column holds the directory and file tree; every node shows its synthetic counters, rolled up from all descendants (E18), in columns on the right.

- Tree column (pinned left): indent, expand arrow, folder or file icon, name. Expanding a folder loads its children from `/files/tree` with `applyTransaction` (client-side row model). Keyboard: arrow keys move, → / ← expand and collapse, Enter opens the focus page.
- Counter columns: scanned, read, written, deleted (events); distinct files per kind; lines read; lines +/−; sessions; last access; a stacked mini bar of scan/read/write proportions. Every column is sortable among siblings.
- Filter bar: project, date range, session, branch, pattern, include heuristics, include subagents. A change re-queries the expanded nodes, and filters are kept in the URL.
- Selecting a node opens its focus page; Ctrl-click opens it in a new browser tab.

**Focus page** (`/projects/:id/files/:pathId`)

A detail page for one file or directory, showing every message that scanned, read, wrote or deleted files in it. It inherits the tree view’s filters.

1. Header: clickable breadcrumb of the path; scope toggle **subtree** (default) or **this node only**; counter tiles for scanned, read, written and deleted (events and distinct files), sessions, first and last access.
2. Activity chart: events per day, stacked by kind (AG Charts Community).
3. Messages, in tabs Scanned · Read · Written · Deleted · All: an infinite grid with one row per tool call that targeted the subtree. Columns: time, session, agent, tool, target path (relative to the focused directory), files hit, input summary (command, search pattern, edit size), status, lines.
4. Context panel: selecting a message row opens a side panel with the triggering user prompt, the assistant text of the same turn, the tool input JSON, the result head, and links to the session timeline and the raw entry.
5. Children: a grid of the direct children with the same counters; a click re-focuses on that child.
6. Hot files: top 20 files in the subtree for the selected tab’s kind.
7. Sessions: the sessions that touched the subtree, with per-kind counts; a click opens Session detail on its Files tab, filtered to this path.

*Diagram: Selecting a folder in the tree opens its focus page (wireframe · file tree view and focus page)*

File tree view · /projects/:id/files · Name · Scanned · Read · Written · Deleted · Sessions · Last\
▾ src\
▾ main/java\
▸ ingest\
▸ patterns\
▸ test\
▸ docs\
counters roll up from descendants\
select node (click or Enter)\
Focus page · /projects/:id/files/:pathId · src / main/java / patterns · subtree \| this node\
Scanned · events · files · Read · events · files · lines · Written · events · files · +/− lines · Deleted, sessions · first / last access\
Activity per day, stacked by kind\
Scanned · Read · Written · Deleted · All\
time · session · tool · target · input · status\
Context panel · triggering user prompt · assistant text of the turn · tool input, result head · links: timeline, raw entry\
Children (click to refocus) · Hot files (top 20) · Sessions

In this wireframe the grey bars stand for counter values, and the highlighted rows are the selected node and the selected message.

**Message viewer**

Every message body shown in the UI (prompts, assistant text, tool inputs, tool results, raw entries) goes through one `MessageViewer` component. It has format tabs, and only the tabs that apply to that content are enabled.

| Tab | Shown when | Rendering |
| --- | --- | --- |
| Raw | always | plain text, monospace, line numbers |
| JSON | content parses as JSON, or is a JSON tool input or raw entry | pretty-printed (2-space indent), foldable |
| YAML | content is JSON or YAML | JSON converted to YAML, or YAML as is |
| Code: detected language | a language is detected (Java, Python, HTML, TypeScript/JavaScript, shell, SQL, XML, Markdown, …) | syntax highlighted |
| Markdown preview | detected Markdown; default tab for assistant text, plans (E11), .md file reads and writes, CLAUDE.md and MEMORY.md | two sub-views: Rendered (GitHub-flavoured: tables, task lists, fenced code highlighted with the same CodeMirror languages, heading outline for long texts) and Source (Markdown syntax highlighted); sanitized |
| HTML preview | detected HTML | sandboxed `iframe` (no scripts), sanitized |
| Diff | Edit and MultiEdit calls | `old_string` vs `new_string`, unified or side-by-side |

The default tab is the most specific one detected. The user’s last choice per content kind is remembered. Search within the content and copy are available in every tab.

**Language detection** runs in three steps; the first that gives an answer wins:

1. Context (deterministic, done on the server at ingest): Read results and Edit/Write content take the language of the `file_path` extension; Bash input is shell; Grep output is grep-prefix; tool inputs are JSON. Stored as `content_format` and filterable.
2. Structural sniffing in the browser: `JSON.parse` succeeds → JSON; a YAML parse gives a mapping or sequence → YAML; a leading `<` that parses as markup → HTML or XML; `@@`/`---`/`+++` → diff; Markdown headings or fences → Markdown.
3. Statistical fallback: highlight.js `highlightAuto`, limited to the configured language subset, with a minimum relevance score. Below the threshold, Raw stays the default.

**Libraries**

| Need | Library |
| --- | --- |
| Read-only code view, folding, search | CodeMirror 6 with `@codemirror/lang-*` (java, python, html, javascript, json, yaml, xml, sql, markdown) and `@codemirror/legacy-modes` for shell |
| Angular wrapper | `@ks89/ngx-codemirror6` (Angular 21 support) or `@acrodata/code-editor` (standalone component, `ngModel`) |
| Diff | `@codemirror/merge` |
| JSON ↔ YAML | `yaml` (eemeli) |
| Language guess (fallback) | highlight.js `highlightAuto` (core plus the languages above only) |
| Markdown | `marked` |
| HTML sanitizing | `DOMPurify` |

All viewer libraries are lazy-loaded with the viewer component, so the grids load without them.

**Pattern editor UX**

1. Pick a tool from a dropdown of tool names seen in the data, with call counts, or type a glob.
2. Pick a syntax. The field defaults to the tool’s main input field.
3. Type the expression. The debounced preview shows the match count, the share of that tool’s calls, and sample rows.
4. Save. A re-match job runs, and its progress shows inline in the pattern list.
5. The “Unclassified” view lists the most frequent unmatched commands, normalised by stripping arguments after the first two tokens. Clicking one creates a pattern from it.

## Live capture

Phase 4 adds Claude Code hooks that record which files each Bash call actually changed, because the transcript cannot show this. Results feed E15 and merge into the Modified files view, tagged with source `hook`.

- **Hook binary**: `ccsa-hook`, a single Java program built as a GraalVM native image so it starts in about 20 ms. It is registered for `PreToolUse` and `PostToolUse` with matcher `Bash`, and reads the hook JSON from stdin (`session_id`, `cwd`, `tool_input`, and `tool_use_id` when present).
- **Pre**: snapshot `git status --porcelain -uall -z` plus content hashes for the dirty paths. If `cwd` is not a git repo, use an mtime marker file.
- **Post**: snapshot again, diff, and append `{sessionId, toolUseId, cmd, path, op}` to `~/.ccsa/capture/<sessionId>.jsonl`. Always exit 0, so a capture failure never blocks Claude.
- **Ingest**: the capture files are a fourth source, joined to `tool_call` by `toolUseId`, or by timestamp and command when the id is missing.
- **Session-level net change**: `SessionStart` records `HEAD` and the dirty set; `SessionEnd` diffs against them. This catches background writers the per-call snapshots miss.
- **Installer**: `ccsa hooks install [--project|--user]` merges entries into `settings.json` idempotently and backs up the file first. `ccsa hooks uninstall` reverses it.

Known limits: gitignored paths are not seen in git mode, writes outside `cwd` are excluded, and the cost is two `git status` runs per Bash call. That is fine below about 50k tracked files; above it, configure path filters.

## Non-functional requirements

Session data holds source code, prompts and possibly secrets. ccsa is therefore local-only by default, and the performance targets from the overview are release gates.

| Area | Requirement |
| --- | --- |
| Performance | Targets in the overview; parser memory bounded per file (streaming), heap ≤ 1 GB for a 5 GB corpus |
| Robustness | Truncated or malformed lines never abort an ingest; files being written are tailed safely; DB writes are idempotent per session |
| Schema drift | Unknown types and fields are kept raw and reported; a new Claude Code version never breaks ingest |
| Security | Binds to 127.0.0.1 by default; bearer token required on any other address; CORS limited to the web origin; no outbound network calls |
| Privacy | Secret redaction on display and export (regex pack for tokens, keys, `.env` values), configurable; thinking blocks hidden by default; export warns when unredacted |
| Read-only | Never writes under `~/.claude` (the hook installer edits `settings.json` only on an explicit command, with a backup) |
| Portability | macOS, Linux, Windows (WSL paths handled); Java 21+; one jar with the Angular build embedded; Docker image; optional native CLI |
| Observability | Micrometer metrics (ingest rate, lines skipped, query latency), structured logs, `ingest_run` history |
| Accessibility | AG Grid keyboard navigation; WCAG AA contrast in light and dark themes |

## Testing strategy

Testing rests on a versioned corpus of real, redacted session files, plus golden-file tests on every extract. Determinism makes golden files exact.

- **Fixture corpus** (`ccsa-fixtures`): sessions covering resume, fork, subagents, compaction, interrupts, truncated last line, images, MCP tools, and Bash with side effects. Each fixture records the Claude Code version that produced it. A `redact` tool cleans new captures.
- **Parser**: a round-trip test on every fixture, where parse and re-serialize equal the original JSON semantically. Unknown-field detection gets its own test. Property tests (jqwik) cover random truncation and line shuffles within a file.
- **Extractors**: golden JSON per extract per fixture, byte-compared. An invariant suite checks that token totals equal the sum per `message.id`, that every `tool_result` pairs with a `tool_use` or is flagged orphan, and that there are no duplicate `uuid`s.
- **Patterns**: a table-driven matcher test for each syntax (rule, glob, regex, JSONPath) and both modes (all, first). A re-match job test checks the result equals a full re-index.
- **Translator**: grid request → SQL snapshot tests; injection tests with hostile `colId` and filter values; results checked against an in-memory reference implementation.
- **Integration**: Spring Boot tests against a temporary H2 file database, including concurrent CLI and server access through AUTO\_SERVER, and recovery after an unclean shutdown.
- **Web**: component tests (Jest or Vitest); Playwright end-to-end tests on the sessions grid, the pattern editor preview and drill-down, against a seeded server.
- **Performance**: JMH for the parser, plus a 5 GB synthetic corpus ingest benchmark in nightly CI with regression thresholds.
- **Drift watch**: a scheduled CI job installs the latest Claude Code, records a scripted session and runs `ccsa drift`. It fails on new unknown types.

## Delivery plan

The plan has five phases over an estimated 14 weeks for one developer. The MVP, including user-defined tool patterns and their statistics, ships at gate G4 after week 11.

*Diagram: MVP with tool-pattern stats ships at week 11; live capture follows (delivery roadmap · 5 phases, 4 gates)*

Estimate for one developer, 14 weeks to full scope\
Spike, corpus · Weeks 1–2 · parser, drift · redacted fixtures\
Core + CLI · Weeks 3–5 · assembler, · E01–E08, digest\
Store, API, E17 · Weeks 6–8 · ingest, grid API, · tool patterns\
Angular UI · Weeks 9–11 · grids, pattern · editor + stats\
Live capture · Weeks 12–14 · hooks, E15, · P1/P2 extracts\
G1 · 100% round-trip\
G2 · golden outputs\
G3 · p95 ≤ 300 ms\
G4 MVP release · E2E suite green

Each gate is a hard exit criterion. A phase does not start until the previous gate passes on CI.

### Phase 0: spike and corpus (weeks 1–2)

- [ ] Maven multi-module skeleton, CI (build, test, Spotless, Error Prone)
- [ ] Collect 30+ real sessions across Claude Code versions; build the `redact` tool; commit `ccsa-fixtures`
- [ ] Streaming parser with the `Entry` and content-block sealed hierarchies, raw preservation and `SourcePos`
- [ ] Round-trip test plus `DriftReport`; `ccsa drift` CLI command
- [ ] JMH parser benchmark baseline
- [ ] **G1**: 100% of corpus lines round-trip; throughput ≥ 50 MB/s

### Phase 1: core and CLI (weeks 3–5)

- [ ] `SessionAssembler`: uuid dedup, `parentUuid` tree, sidechains, resumed predecessor, subagent merge
- [ ] `ToolCall` pairing and `AssistantTurn` grouping by `message.id`
- [ ] `RowSchema` utility (record → columns → JSON → grid schema)
- [ ] Extractors E01–E08 with golden files and invariants
- [ ] Fact digest E14 (Markdown + JSON, byte-stable)
- [ ] `PatternSet` compiler: rule, glob, regex (RE2/J), JSONPath; all/first modes; built-in pattern pack
- [ ] picocli CLI: `extract`, `digest`, `patterns test`
- [ ] **G2**: golden outputs stable on the whole corpus; invariant suite green

### Phase 2: store, API and tool patterns (weeks 6–8)

- [ ] Flyway schema for H2 (file mode); jOOQ codegen with the H2 dialect
- [ ] Ingest pipeline: discovery, offset tailing, per-session transactions, archive, `WatchService`
- [ ] Pattern tables, materialized `tool_call_match`, background re-match job, `pattern_stat_day` rollup
- [ ] `GridQueryTranslator`: paging, filters, sort, groupBy views with aggregations including p95; column whitelist
- [ ] REST endpoints, OpenAPI, Problem Details, SSE job progress, CSV/XLSX streaming export
- [ ] Pattern CRUD, preview, YAML import/export
- [ ] Integration suite on a temporary H2 file database; 5 GB ingest benchmark
- [ ] **G3**: grid query p95 ≤ 300 ms at 1M tool calls; initial 5 GB index ≤ 3 min

### Phase 3: Angular UI (weeks 9–11)

- [ ] App shell, routing, OpenAPI-generated client, theme (light and dark)
- [ ] Generic infinite-row-model grid component driven by `/schema`, with column-state persistence
- [ ] Projects, Sessions, Session detail tabs, Extract explorer, Search, Index status
- [ ] Tool patterns screen: grouped list, editor, live preview, Unclassified view
- [ ] Pattern stats screen: grouped grid, sparklines, time-series chart, drill-down to tool calls
- [ ] Custom Community components: multi-select filter, SVG sparkline cell, indented tree renderer, group-by selector with breadcrumb drill-down
- [ ] Playwright end-to-end suite; single-jar packaging and Docker image
- [ ] **G4 MVP release**: E2E suite green; release notes; tagged v1.0

### Phase 4: live capture and extras (weeks 12–14)

- [ ] `ccsa-hook` native binary; `ccsa hooks install/uninstall`
- [ ] Capture ingest and E15 merge into Modified files
- [ ] P1 extracts: E09–E13; P2: E16 full-text search
- [ ] Saved grid views on the server; secret-redaction pack refinements
- [ ] Nightly drift-watch CI job against the latest Claude Code

## Risks and decisions

The largest risk is the undocumented JSONL format, which changes with Claude Code releases. The drift tooling and the raw-preserving model are the mitigation.

| Risk | Impact | Mitigation |
| --- | --- | --- |
| JSONL schema changes in a Claude Code release | Extracts silently wrong or empty | Raw preservation, `DriftReport`, nightly drift CI, extractor invariants |
| Claude Code deletes old transcripts | History lost before indexing | Archive copy on ingest (default on) |
| H2 slows down on a large corpus (> 5 GB raw, > 5M tool calls) | Stats and grid queries over the 300 ms target | Daily rollups, composite indexes on `(pattern_id, day)` and `(session_id, ts)`, tool\_result bodies kept out of the database; jOOQ keeps a later PostgreSQL switch to a dialect change |
| H2 file damaged by a crash or a second process opening it without `AUTO_SERVER` | Index unusable | The index is rebuildable from JSONL + archive (`ccsa index --rebuild`); `ccsa db backup`; one URL constant shared by CLI and server |
| No grouping, set filter or tree data in AG Grid Community | More UI code | Server `groupBy` views and custom components (see Angular client); scheduled in phase 3 |
| Secrets in prompts and tool output exposed through the UI | Credential leak | Loopback bind, token auth, redaction pack, unredacted-export warning |
| Hook overhead in large repos | Slower Bash calls in Claude Code | Path filters, opt-in per project, timing metric in the capture log |
| Attributed tokens per pattern misread as exact | Wrong cost conclusions | Labelled as estimate in the UI and API; method documented |
| Regex patterns that are too costly (backtracking) | Re-match job stalls | RE2/J engine for user regex, a timeout per evaluation, preview limits |

**Decisions (21 Dec 2026)**

| Question | Decision |
| --- | --- |
| Database | H2 2.x, file mode |
| AG Grid edition | Community only |
| Deployment | Single machine, local `~/.claude` only |
| Cost estimate | No; token counts only (input, output, cache read, cache creation) |
| Pattern match mode default | `first` (highest-priority pattern wins) |
| Push fact digest into Claude Code | No; export only |
| Codex / Gemini CLI logs | No; Claude Code only |

No open questions remain.
