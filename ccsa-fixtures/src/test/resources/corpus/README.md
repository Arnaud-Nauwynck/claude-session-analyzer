# ccsa fixture corpus

Redacted Claude Code sessions used by parser and extractor tests. Real captures are
added by the corpus bead after running the `redact` tool. Layout mirrors `~/.claude`:
`corpus/<fixture>/claude/projects/<encoded-cwd>/<sessionId>.jsonl`, plus
`corpus/manifest.yaml` (fixture -> Claude Code version and covered features).
