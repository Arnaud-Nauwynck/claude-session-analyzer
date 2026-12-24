# ccsa: Claude Session Analyzer

ccsa parses Claude Code session JSONL files (`~/.claude/projects/**/*.jsonl`) deterministically,
with no LLM involved, and computes structured extracts from them (files changed, commands run,
errors, token usage, tasks, tool-pattern statistics…).

## Modules

| Module | Role |
| --- | --- |
| `ccsa-core` | Framework-free library: parser, session model, extractors, pattern matcher, digest (no Spring) |
| `ccsa-store` | H2 schema (Flyway), ingest writer, grid query translator (jOOQ) |
| `ccsa-server` | Spring Boot REST API, watcher, jobs, hosts the web UI (port 7878) |
| `ccsa-cli` | picocli command line (`ccsa index`, `extract`, `digest`, `drift`, …) |
| `ccsa-hook` | Bash side-effect capture hook |
| `ccsa-web` | Angular + AG Grid Community UI |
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

## Install and run

The distributable is one jar, `ccsa-server/target/ccsa.jar`, holding the server, the web UI and the
command line. Build it with `./mvnw package -DskipTests` (`mvnw.cmd` on Windows), then copy it
anywhere. Running it needs Java 21 or later (a JRE is enough).

```bash
java -jar ccsa.jar index    # index ~/.claude into ~/.ccsa (incremental)
java -jar ccsa.jar          # UI and API on http://127.0.0.1:7878/
java -jar ccsa.jar --help   # all commands
```

With no arguments, or only `--name=value` options (for example `--server.port=8080`), the jar starts
the server. Anything else is a command line call. There is no separate CLI jar.

The jar's manifest allows native access, so `java -jar ccsa.jar` starts without warnings on JDK 24
and later. When running the classes another way (an IDE launch of `ccsa.server.Launcher` on such a
JDK), add the VM option `--enable-native-access=ALL-UNNAMED`.

The server binds to 127.0.0.1. On any other address (`--server.address=0.0.0.0`) the API requires
`Authorization: Bearer <token>`: set the token with `CCSA_TOKEN`, or read the generated one from the
startup log. The web UI asks for the token when the server refuses a request, and keeps it in the
browser's local storage until you choose "Forget token".

On 127.0.0.1 no token is needed, so requests are only accepted with a loopback `Host` name, and
writes only from the server's own pages or `ccsa.cors-origin` (otherwise 403). Behind a local reverse
proxy that keeps another `Host`, list it: `--ccsa.allowed-hosts=ccsa.internal`.

The sessions are read from `$CLAUDE_CONFIG_DIR`, else `~/.claude`, and never written. The database
is kept in `$CCSA_HOME`, else `~/.ccsa`.

Indexing (`ccsa index`, the watcher and the server's "Re-index now") classifies calls with one
pattern file: `ccsa index --patterns <file>` (server: `--ccsa.patterns.file=<file>`), else the nearest `.ccsa/patterns.yaml` at or above the
current directory, plus the file rules stored from the UI. Unchanged sessions are skipped, so after
editing the file run `ccsa index --rebuild`.

### macOS

Install a JDK, for example `brew install openjdk@21` (follow the printed note to put it on the
`PATH`), then run the commands above.

### Linux

Install a Java 21 package, for example `sudo apt install openjdk-21-jdk` (Debian, Ubuntu) or
`sudo dnf install java-21-openjdk-devel` (Fedora), then run the commands above.

### Windows and WSL

Run ccsa where Claude Code runs. For Claude Code in WSL, follow the Linux steps inside WSL; the
server is reachable from the Windows browser at http://localhost:7878/. For Claude Code on Windows
itself, install a Java 21 JDK (`winget install EclipseAdoptium.Temurin.21.JDK`) and run
`java -jar ccsa.jar` in PowerShell; the defaults are then `%USERPROFILE%\.claude` and
`%USERPROFILE%\.ccsa`.

### Docker

```bash
docker build -t ccsa .
mkdir -p ~/.ccsa    # otherwise Docker creates it, owned by root
export CCSA_TOKEN="$(openssl rand -hex 32)"
docker run -d --name ccsa \
  --user "$(id -u):$(id -g)" \
  -p 127.0.0.1:7878:7878 \
  -e CCSA_TOKEN \
  -v "$HOME/.claude:/data/.claude:ro" \
  -v "$HOME/.ccsa:/data/.ccsa" \
  ccsa
docker exec ccsa java -Duser.home=/data -jar /app/ccsa.jar index
curl -H "Authorization: Bearer $CCSA_TOKEN" http://127.0.0.1:7878/api/v1/index/status
```

Inside the container the server binds to 0.0.0.0, hence the token. `-p 127.0.0.1:…` keeps the port
closed to the rest of the network. `--user` lets the container read your session files and write
`~/.ccsa`. Project directories are not mounted, so ccsa cannot look at the repositories themselves.
On Windows, run these commands inside WSL.

With **podman** (rootless), use `podman` in place of `docker` and add `--userns=keep-id` to `podman run`.
Without it, `--user "$(id -u):$(id -g)"` maps to a subordinate UID, so the read-only `~/.claude` mount
is unreadable (`Permission denied`) and H2 fails to open `~/.ccsa`. The Dockerfile uses fully qualified
base image names (`docker.io/library/…`) so that podman does not need a registry search list.

## Capture hook

`ccsa-hook` records which files each Bash call changed, in `~/.ccsa/capture/<sessionId>.jsonl`.
Building the native binary `ccsa-hook/target/ccsa-hook` needs a GraalVM JDK 21+:

```bash
GRAALVM_HOME=/path/to/graalvm ./mvnw -Pnative -pl ccsa-hook -am package
```

Register it with the CLI, and remove it again:

```bash
ccsa hooks install --hook /path/to/ccsa-hook   # --user (default) or --project; --dry-run shows the diff
ccsa hooks uninstall
```

`--user` edits `settings.json` of `$CLAUDE_CONFIG_DIR` (else `~/.claude`); `--project` edits
`.claude/settings.local.json` of the current directory, as the binary path is specific to the machine.
It registers `PreToolUse`, `PostToolUse` and `PostToolUseFailure` (matcher `Bash`), `SessionStart` and
`SessionEnd`, keeps all other settings, and first copies the file to
`<name>.ccsa-backup-<timestamp>`. `--hook` defaults to `ccsa-hook` on the `PATH`. Paths to ignore go
in `~/.ccsa/capture/exclude`, one glob per line.

Known limits: gitignored paths are unseen in a git repository; writes outside the session's working
directory are excluded; outside git, `.git` and `node_modules` are skipped and at most 20000 files
are compared; background commands are only seen by the session net change; parallel commands may be
credited with each other's writes. Each Bash call costs two `git status` and hashes every dirty file
twice: with 10 KiB files, each of the two hooks took about 10 ms for 100 dirty files, 60 ms for 1000
and 150 ms for 5000.

A session started or resumed takes a new baseline for its net change (only compaction keeps it), and
snapshots of sessions untouched for 30 days are deleted. `capture/hook.log` is rotated at 1 MiB into
`hook.log.1`. A session's capture log stops growing at 16 MiB and is never deleted automatically:
it is the only record of those changes.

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

Tasks are tracked as beads in `.beads/` with the `bd` CLI (beads): `bd ready`.
