# Agent Instructions

This project uses **bd** (beads) for issue tracking. The rules and session protocol are in the Beads block below.

## Non-Interactive Shell Commands

**ALWAYS use non-interactive flags** with file operations to avoid hanging on confirmation prompts.

Shell commands like `cp`, `mv`, and `rm` may be aliased to include `-i` (interactive) mode on some systems, causing the agent to hang indefinitely waiting for y/n input.

**Use these forms instead:**
```bash
# Force overwrite without prompting
cp -f source dest           # NOT: cp source dest
mv -f source dest           # NOT: mv source dest
rm -f file                  # NOT: rm file

# For recursive operations
rm -rf directory            # NOT: rm -r directory
cp -rf source dest          # NOT: cp -r source dest
```

<!-- BEGIN BEADS INTEGRATION v:1 profile:minimal hash:cdcea925 -->
## Beads Issue Tracker

This project uses **bd (beads)** for issue tracking. Run `bd prime` to see full workflow context and commands.

### Quick Reference

```bash
bd ready              # Find available work
bd show <id>          # View issue details
bd update <id> --claim  # Claim work
bd close <id>         # Complete work
```

### Rules

- Use `bd` for ALL task tracking — do NOT use TodoWrite, TaskCreate, or markdown TODO lists
- Run `bd prime` for detailed command reference and session close protocol
- Use `bd remember` for durable project facts — not per-tool memory files, which fragment across accounts; keep per-operator preferences in your harness's own memory

**Architecture in one line:** issues live in a local Dolt DB; sync uses `refs/dolt/data` on your git remote; `.beads/issues.jsonl` is a passive export. See https://github.com/gastownhall/beads/blob/main/docs/core-concepts/sync-concepts.md for details and anti-patterns.

## Agent Context Profiles

The managed Beads block is task-tracking guidance, not permission to override repository, user, or orchestrator instructions.

- **Conservative (default)**: Use `bd` for task tracking. Do not run git commits, git pushes, or Dolt remote sync unless explicitly asked. At handoff, report changed files, validation, and suggested next commands.
- **Minimal**: Keep tool instruction files as pointers to `bd prime`; use the same conservative git policy unless active instructions say otherwise.
- **Team-maintainer**: Only when the repository explicitly opts in, agents may close beads, run quality gates, commit, and push as part of session close. A current "do not commit" or "do not push" instruction still wins.

## Session Completion

This protocol applies when ending a Beads implementation workflow. It is subordinate to explicit user, repository, and orchestrator instructions.

1. **File issues for remaining work** - Create beads for anything that needs follow-up
2. **Run quality gates** (if code changed) - Tests, linters, builds
3. **Update issue status** - Close finished work, update in-progress items
4. **Handle git/sync by active profile**:
   ```bash
   # Conservative/minimal/default: report status and proposed commands; wait for approval.
   git status

   # Team-maintainer opt-in only, unless current instructions forbid it:
   git pull --rebase
   git push
   git status
   ```
5. **Hand off** - Summarize changes, validation, issue status, and any blocked sync/commit/push step

**Critical rules:**
- Explicit user or orchestrator instructions override this Beads block.
- Do not commit or push without clear authority from the active profile or the current user request.
- If a required sync or push is blocked, stop and report the exact command and error.
<!-- END BEADS INTEGRATION -->

## Build & Test

_Add your build and test commands here_

```bash
# Example:
# npm install
# npm test
```

## Architecture Overview

_Add a brief overview of your project architecture_

## Conventions & Patterns

### Angular UI (`ccsa-web/`) — Styling

- **Use standard Bootstrap classes first.** Build layout, spacing, typography, buttons, forms, tables, cards, badges, alerts and flex/grid helpers with Bootstrap's built-in classes (e.g. `d-flex`, `gap-2`, `mt-3`, `btn btn-primary`, `table table-sm`, `form-control`, `card`) before writing any CSS.
- **Write as little custom CSS as possible.** Only add a rule when no Bootstrap class (or combination of them) fits. Do not re-create utilities Bootstrap already provides.
- **Shared custom CSS classes live in `ccsa-web/src/styles.css`.** When a project-specific style is needed by more than one component, define it once there (using the `--ccsa-*` theme custom properties) and reuse it; do not duplicate it per component.
- **Keep component-local styles only for truly component-specific layout** that no other component will use. Do not copy the same rules into several `styleUrl` / inline `styles` blocks.
- **Do not add new inline `styles:` blocks or `style="..."` attributes** for looks that Bootstrap or a shared class can provide. Existing component-local styles can be migrated when touched.
- Toggle classes with `[class.x]` / `[ngClass]` bindings rather than setting `style` properties in TypeScript.
- Colors, spacing and borders should come from Bootstrap's theme variables/classes or `--ccsa-*` custom properties (see `src/app/theme/palette.ts`), not hard-coded hex values in component files.
- **Bootstrap 5 and `@ng-bootstrap/ng-bootstrap` are installed** in `ccsa-web/` (`bootstrap` CSS is in the `styles` list of `angular.json`, before `src/styles.css`). Use them as the default.
- **Prefer `@ng-bootstrap/ng-bootstrap` components for interactive widgets** instead of hand-written ones: `NgbNav` for tabs, `NgbDropdown` for menus, `NgbModal` for dialogs, `NgbPagination`, `NgbTooltip`, `NgbAlert`, `NgbTypeahead`, etc. These are standalone: import the specific directive/component in the component's `imports` array (no NgModule).
- Use Bootstrap's form and button classes for form controls (`form-control`, `form-select`, `form-check`, `btn-group`) even when the control is inside an AG Grid filter or toolbar.

_Add other project-specific conventions here_
