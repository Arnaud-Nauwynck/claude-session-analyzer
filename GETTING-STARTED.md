# Getting started with ccsa

ccsa (Claude Session Analyzer) reads the session files that Claude Code writes on your machine and
turns them into tables you can filter, sort, group and export. It shows, for example, which files a
session changed, which commands it ran, which errors occurred, and how many tokens each part used.

ccsa works on your computer only. It does not send anything anywhere, it does not use an AI model to
analyse your sessions, and it never changes your Claude Code files. Running it twice on the same
data gives the same result.

This guide is for people who use ccsa. For building it from source, see the [README](README.md).

---

## 1. What you need

- **Java 21 or later.** A runtime (JRE) is enough. Check with:

  ```bash
  java -version
  ```

  If the command is missing or shows a version below 21, install a JDK (see [Install Java](#install-java)).
- **Claude Code**, with at least one session already recorded. ccsa reads the files in
  `~/.claude/projects/`. If you have never used Claude Code on this machine, there is nothing to show yet.
- **The `ccsa.jar` file.** It is a single file that contains the server, the web interface and the
  command line. Get it from the release you were given, or build it yourself with
  `./mvnw package -DskipTests`; the jar is then at `ccsa-server/target/ccsa.jar`.

## 2. Install Java

| System | Command |
| --- | --- |
| macOS | `brew install openjdk@21` (then follow the note Homebrew prints to put it on your `PATH`) |
| Debian, Ubuntu | `sudo apt install openjdk-21-jdk` |
| Fedora | `sudo dnf install java-21-openjdk-devel` |
| Windows | `winget install EclipseAdoptium.Temurin.21.JDK` (in PowerShell) |

On WSL, install Java inside WSL, the same way as on Linux.

## 3. First run

Open a terminal in the folder where `ccsa.jar` is, and run:

```bash
java -jar ccsa.jar index
```

This reads all your sessions and stores them in a local database in `~/.ccsa`. The first run can take
a while when you have a long history; later runs only process sessions that changed.

Then start the application:

```bash
java -jar ccsa.jar
```

Leave this terminal open while you use ccsa. Open **http://127.0.0.1:7878/** in your browser.
Stop the server with `Ctrl-C`.

> **Tip:** if the web page shows no sessions, the index is empty. Run `java -jar ccsa.jar index`
> again, or open the **Index** page in the web interface to see its status.

## 4. The web interface

The sidebar gives you these pages:

| Page | What it shows |
| --- | --- |
| **Projects** | Your projects (one per folder Claude Code was run in). Open one to see its sessions and its files. |
| **Sessions** | All indexed sessions, newest first. Open a session to see its detail, with one tab per kind of information. |
| **Files** (under a project) | A tree of the files the project touched, with a focus page for each file. |
| **Extracts** | The raw tables, one per extract (see [What an extract is](#what-an-extract-is)). Pick one from the list. |
| **Patterns** | Your named groups of tool calls (see [Tool patterns](#tool-patterns)). |
| **Pattern stats** | Statistics for each pattern: how many tool calls matched it. |
| **Search** | Full-text search over your prompts, Claude's replies and the commands it ran. |
| **Index** | When the index was last updated, and how many sessions it holds. |

Common actions in the tables:

- **Sort**: click a column header.
- **Filter**: use the filter row or the column menu.
- **Export**: download the current result as **CSV**, **XLSX** or **JSON**. The export contains the
  full result, not only the rows on screen.
- **Theme**: switch between light and dark mode in the header.

## 5. Keeping the index up to date

By default the index is updated only when you run `index`. To have it follow your work automatically,
leave a second terminal running:

```bash
java -jar ccsa.jar index --watch
```

ccsa then re-indexes a session shortly after its file changes, and stops with `Ctrl-C`. On macOS, if
updates are not picked up, add `--poll`, which checks the files every two seconds instead.

You can also run `index` again at any time; it is always safe.

## 6. Command line

The same jar has commands for the terminal. Show all of them with:

```bash
java -jar ccsa.jar --help
```

The commonly used ones:

```bash
# List sessions, newest first; limit to the last 7 days
java -jar ccsa.jar sessions --since 7d

# Only the sessions of one project (the encoded project folder name)
java -jar ccsa.jar sessions --project <encoded-project>

# Summary of one session, as Markdown (default) or JSON
java -jar ccsa.jar digest <session-id-or-prefix>
java -jar ccsa.jar digest <session-id-or-prefix> --format json

# Rows of one extract for one session (E01 to E18), as JSON (default) or CSV
java -jar ccsa.jar extract E03 <session-id-or-prefix> --format csv

# List all extracts with their names
java -jar ccsa.jar extract --list

# Check whether Claude Code wrote entry types ccsa does not know yet
java -jar ccsa.jar drift
```

A session can be named by its full id or by the first few characters of it. If the prefix matches
more than one session, ccsa stops and lists the candidates; add more characters.

Exit codes: `0` means success, `1` a read or index failure, `2` a usage error, and `3` that no
session or drift was found, depending on the command.

### Maintenance

```bash
java -jar ccsa.jar index --rebuild   # clear the index and read every session again
java -jar ccsa.jar db backup         # copy the database
java -jar ccsa.jar db compact        # shrink the database file (stop the server first)
```

Use `--rebuild` if the index looks wrong. Compaction is needed after large deletions; it cannot run
while the server is open.

## 7. Where things are stored

| What | Where | Notes |
| --- | --- | --- |
| Your session files | `~/.claude` (or `$CLAUDE_CONFIG_DIR`) | ccsa only reads them. |
| The index database | `~/.ccsa` (or `$CCSA_HOME`) | Safe to delete; `index --rebuild` recreates it. |
| Archive of indexed files | `~/.ccsa/archive` | Compressed copies of indexed files. Turn off with `index --no-archive`. |
| Browser settings | Browser local storage | Your theme, grid layout and access token. |

On Windows the defaults are `%USERPROFILE%\.claude` and `%USERPROFILE%\.ccsa`.

To change the port or other settings, pass them as options, for example:

```bash
java -jar ccsa.jar --server.port=8080
```

## 8. Access and security

- The server listens only on **127.0.0.1**, so only programs on your own machine can reach it.
- If you make it listen on another address, for example `--server.address=0.0.0.0`, every request must
  carry a token. Set your own with the `CCSA_TOKEN` environment variable, or read the generated one
  from the startup log. The web interface asks for the token when needed and remembers it in the
  browser until you choose **Forget token**.

## 9. Running with Docker or Podman

If you prefer a container, build the image from the repository and run it on loopback:

```bash
docker build -t ccsa .
mkdir -p ~/.ccsa
export CCSA_TOKEN="$(openssl rand -hex 32)"
docker run -d --name ccsa \
  --user "$(id -u):$(id -g)" \
  -p 127.0.0.1:7878:7878 \
  -e CCSA_TOKEN \
  -v "$HOME/.claude:/data/.claude:ro" \
  -v "$HOME/.ccsa:/data/.ccsa" \
  ccsa
docker exec ccsa java -Duser.home=/data -jar /app/ccsa.jar index
```

Then open http://127.0.0.1:7878/ and enter the value of `CCSA_TOKEN` when asked. With Podman, use
`podman` instead of `docker` and add `--userns=keep-id` to `podman run`. The container cannot see your
project folders, only your Claude session files.

## What an extract is

An **extract** is one table computed from your sessions. Each row keeps the session id and the entry
it came from, so you can always trace a value back to the original.

| Id | Table |
| --- | --- |
| E01 | Session summary |
| E02 | Assistant turns |
| E03 | Tool calls |
| E04 | Modified files |
| E05 | File reads |
| E06 | Bash commands |
| E07 | Errors |
| E08 | Your prompts |
| E09 | Tasks |
| E10 | Subagents |
| E11 | Plans |
| E12 | Compactions |
| E13 | Context growth |
| E18 | File events |

Subagent rows are included and marked with their agent id. Thinking blocks are counted but hidden by
default.

### Known limits to keep in mind

- **Bash side effects are a guess.** Claude Code records only the command text, so the files a shell
  command changed are inferred from it. Those rows are marked as heuristic and can be incomplete.
- **Attributed tokens are estimates.** The output tokens of a reply are split evenly over the tool
  calls in it.
- **No cost figures.** ccsa shows token counts only; it has no price table.
- **Only this machine.** ccsa reads the Claude Code files of the machine it runs on. It does not read
  claude.ai chats or other tools' logs.
- **Large histories are slow.** A first index of several gigabytes can take many minutes and needs
  free disk space. See [docs/perf.md](docs/perf.md).

## Tool patterns

A **tool pattern** gives a name to a family of tool calls, for example "all Maven test runs" or
"every edit under `src/`". Write it like `Bash(mvn*test*)`: the tool name, then a pattern in brackets, with `*` as a wildcard. Patterns are used in **Patterns** and **Pattern stats**, and can be passed to the
`--patterns` option of `digest`, `extract` and `patterns`. You can add, preview, import and export
them in the web interface.

## Troubleshooting

| Symptom | What to do |
| --- | --- |
| `java: command not found`, or `unsupported class file version` | Install Java 21 (section 2) and check `java -version`. |
| The page at 127.0.0.1:7878 does not load | Keep the server terminal open; check that nothing else uses port 7878, or start on another port with `--server.port=8080`. |
| The page is empty | Run `java -jar ccsa.jar index`, then reload. Check the **Index** page. |
| The page asks for a token | You are using a non-loopback address or Docker. Enter the token from `CCSA_TOKEN` or the startup log. |
| A session is missing | It may not have been indexed yet, or the session file was unreadable. Run `index` again; a failure is reported in its output. |
| Results look wrong after an update | Run `java -jar ccsa.jar index --rebuild`. |
| `Permission denied` under Docker or Podman | Check the `--user` and `--userns=keep-id` options in section 9. |
| `index` reports unknown entry types | Claude Code has written a format ccsa does not know yet. Run `ccsa drift` and report the output. |

Still stuck? Open an issue with the output of `java -jar ccsa.jar --version`, your operating system,
and the exact command and error message.
