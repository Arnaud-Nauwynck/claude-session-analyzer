# Session digest: 44444444-0000-4000-8000-000000000001

- Project: -home-user-proj
- Working directory: /home/user/proj (repo root: /home/user/proj)
- Branch: main (all: main)
- Started: 2026-01-01T10:01:00Z · Ended: 2026-01-01T10:09:00Z · Duration ms: 480000
- Models: <synthetic>, claude-sonnet-5-6
- Claude Code: 2.1.354
- Resumed from: n/a
- Subagents: 0 · Turns: 4 · User prompts: 2 · Tool calls: 3
- Tokens: input 36, output 15, cache read 0, cache creation 0
- Title: run the tests and clean up

## Goal
> run the tests and clean up

## Last prompts
- [Request interrupted by user]

## Files changed
- none

## Commands run
- `npm test` — FAILED
- `rm -rf dist` — FAILED

## Errors and interrupts
- TOOL_ERROR Bash @ 2026-01-01T10:03:00Z: FAIL: 2 tests failed
- TOOL_REJECTED Bash @ 2026-01-01T10:05:00Z: The user doesn't want to proceed with this tool use. The tool use was rejected.
- USER_INTERRUPT @ 2026-01-01T10:06:00Z: [Request interrupted by user]
- API_ERROR @ 2026-01-01T10:08:00Z: request failed before the tool result arrived
- API_ERROR @ 2026-01-01T10:09:00Z: API Error: 529 Overloaded
- ORPHAN_TOOL_USE Read @ 2026-01-01T10:07:00Z

## Tasks
- none

## Accepted plans
- none

## Open items
- Unresolved: Read orphan — no error text

