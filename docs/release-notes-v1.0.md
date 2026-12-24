# ccsa 1.0 release notes (MVP)

ccsa (Claude Session Analyzer) reads your Claude Code session files and turns them into tables you
can filter, sort, group and export. It uses no LLM, gives the same output for the same input, runs
on your machine only and never writes to `~/.claude`.

## Features

**Parsing and indexing**

- Session transcripts, including subagent transcripts, resumed and forked sessions and compaction
  entries. Unknown entry types and fields are kept, and drift from the known schema is reported.
- Secondary sources under `~/.claude`, such as plans, todos and project memory.
- Incremental indexing with a file watcher, stored in an embedded H2 database in `~/.ccsa`.

**Extracts**

- Session summary, token usage, tool-call ledger, files modified and read, Bash commands, errors and
  interrupts, user prompts, tasks, subagent tree, plans, compactions and context growth.
- Fact digest of a session, as Markdown or JSON.
- Full-text search over prompts, assistant text and commands.
- Tool patterns: your own named classifications of tool calls, with a built-in pack, live preview,
  YAML import and export, and statistics per pattern.
- File access: scanned, read, written and deleted files, rolled up per directory, with your own
  detection rules.

**Web UI** (http://127.0.0.1:7878/)

- Projects, sessions and session detail with tabs.
- File tree and file focus pages.
- Extract explorer, tool patterns, pattern statistics, search and index status.
- Light and dark theme.
- Export of full result sets to CSV, XLSX or JSON.

**Command line and packaging**

- One jar, `ccsa.jar`, with the server, the web UI and the commands `index`, `sessions`, `extract`,
  `digest`, `patterns`, `db` and `drift`. It needs Java 21 or later.
- A Docker image built from the repository's `Dockerfile`.
- A REST API under `/api/v1`. It listens on loopback; on any other address it requires a token.

See the [README](../README.md) to install and run.

## Known limits

- **Bash side effects are a heuristic** until the capture hook is complete. The transcript records only the command
  string, so files that a command reads, writes or deletes are guessed from it, and can be missed or
  wrong. These rows are marked as heuristic.
- **Attributed tokens are estimates.** The output tokens of an assistant message are split evenly
  over its tool calls.
- **No cost estimates** and no price tables: token counts only.
- **Community grid only** (AG Grid Community). There are no Enterprise features: grouping is done by
  server views with a group-by selector, and the multi-select filter, tree and sparklines are ccsa's
  own.
- **Large histories are slow in places.** The performance targets are not met. In the
  last 5 GB measurements (1 million tool calls, one development machine, see
  [perf.md](perf.md)):
  - a first index took 13 to 19 minutes (target: 3 minutes);
  - some grid queries took seconds, up to about 50 s for pattern statistics and for filtering by
    date and number together (target: 300 ms);
  - indexing needs about 35 GB of free disk before the database is compacted.
- ccsa indexes one machine's `~/.claude`. It does not read other agents' logs or claude.ai chats.
- Saved grid views on the server and the hook that captures Bash side effects are not in this
  release. Grid column state is kept in the browser.
- The build still carries the version number `0.1.0-SNAPSHOT`, which `ccsa --version` shows (it is taken from the Maven build).
