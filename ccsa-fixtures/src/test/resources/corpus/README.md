# Redacted session corpus

Test corpus for every parser and extractor test. Layout: `<fixture>/claude/...` mirrors the
`~/.claude` tree (`projects/<encoded-cwd>/<sessionId>.jsonl`, `projects/<enc>/<sessionId>/subagents/`,
`plans/`, `file-history/`), so discovery code can point `CLAUDE_CONFIG_DIR` at one fixture.

- `real-NN-*`: real Claude Code sessions, redacted with the `redact` tool (`ccsa.fixtures.redact.RedactMain`).
  Home directory and the author's name replaced; secrets and e-mail addresses replaced by placeholders;
  account and organization UUIDs replaced by the fixed `00000000-0000-4000-8000-00000000000a` / `…0b`.
- `syn-*`: hand-written synthetic fixtures for features the real sessions do not contain.
- `real-secondary`: one redacted plan and one redacted file-history directory.

`manifest.yaml` lists every fixture with its Claude Code versions and the features it covers.
