# Drift watch (nightly CI)

The `drift-watch` workflow (`.github/workflows/drift-watch.yml`) checks that ccsa still understands
the session files written by the latest Claude Code. It runs nightly at 03:17 UTC and can be started
by hand.

## What it does

1. Builds `ccsa-cli` and `ccsa-fixtures` and resolves their runtime classpaths.
2. Installs the latest Claude Code (`npm i -g @anthropic-ai/claude-code@latest`) and records its version.
3. Runs a short, fixed, non-interactive session (`claude -p`) in a temporary git repo, with a
   temporary `CLAUDE_CONFIG_DIR`.
4. Runs `ccsa drift --config-dir <temp config> --json`. Exit codes: `0` no drift, `3` drift found
   (unknown entry types, block types or fields), `1` the config directory could not be read.
5. Uploads the artifact `drift-watch-<run id>`: the drift report (JSON), the exit code, the Claude
   Code version, the `claude -p` output and a redacted copy of the recorded session (a candidate new
   fixture, after review).
6. Fails the job on exit code `3` or `1`.

### Acknowledged entry types

Claude Code writes several entry types that ccsa keeps raw and does not map yet (for example
`last-prompt`, `file-history-snapshot`, `attachment`, `permission-mode`). They are listed in
`KnownSchema.ACKNOWLEDGED_ENTRY_TYPES` in `ccsa-core`. `ccsa drift` still reports them, marked
`acknowledged`, but they do not count as drift, so the job exits `0` for them. Any other unknown
entry type, block type or field still exits `3`. When a type gets a mapping, remove it from the
set. Block types and fields have no acknowledgement list yet, so new ones always fail the job.

## Setup

The job needs one repository secret:

- `ANTHROPIC_API_KEY`: Settings > Secrets and variables > Actions > New repository secret.

The job fails early with a clear message when the secret is missing. The key is never written into
the workflow file.

## Test mode

To prove the job fails on drift, start it by hand with the injection input. It appends an unknown
entry type to the recorded session before the scan:

```bash
gh workflow run drift-watch.yml -f inject_unknown=true
```

The run must end red, with `ccsa drift` reporting exit code 3.

## Notes

- The redaction step uses `ccsa-fixtures` `RedactMain` with the runner's home directory and the
  temporary repo path. Review the uploaded redacted session before adding it to the fixture corpus.
- Local runs on JDK 25 can fail on the Spotless check (`google-java-format` vs. newer javac
  internals). CI pins JDK 21. Locally, `-Dspotless.check.skip=true` works around it.
