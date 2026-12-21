#!/usr/bin/env bash
# ralph.sh: Ralph loop over beads. Each iteration claims one ready bead,
# runs a fresh `claude -p` on it, then closes it or releases it.
# If the script itself gets SIGINT, SIGTERM or SIGHUP, it stops the running
# claude and releases the current bead with the reason "process stopped".
#
# Usage (from the repo root):
#   bash ralph.sh
#   ASSIGNEE=worker-1 MAX_ITER=10 bash ralph.sh
#
# Env vars:
#   ASSIGNEE   name recorded on claimed beads   (default: ralph-<pid>)
#   MAX_ITER   maximum number of iterations      (default: 50)
#   LOG_DIR    where per-bead claude logs go     (default: .ralph-logs)
#   STOP_FILE  create this file to stop cleanly (default: .ralph-stop)
#   CLAUDE_ARGS extra args for claude (default: DEFAULT_CLAUDE_ARGS below);
#               set it to "" to run claude with no extra args

# set -x

set -uo pipefail

ASSIGNEE="${ASSIGNEE:-ralph-$$}"
MAX_ITER="${MAX_ITER:-50}"
LOG_DIR="${LOG_DIR:-.ralph-logs}"
STOP_FILE="${STOP_FILE:-.ralph-stop}"
# Default permissions for the headless agents: edit files without prompting,
# and run `bead` (claim/show/close/release) and Maven (mvn and the ./mvnw wrapper)
# without prompting.
DEFAULT_CLAUDE_ARGS="--permission-mode acceptEdits --allowedTools Bash(bead:*) Bash(git status:*) Bash(mvn:*) Bash(./mvnw:*) Bash(npm:*)"
CLAUDE_ARGS="${CLAUDE_ARGS-$DEFAULT_CLAUDE_ARGS}"

for cmd in bead claude jq; do
  command -v "$cmd" >/dev/null 2>&1 || { echo "ralph: missing command: $cmd" >&2; exit 1; }
done

mkdir -p "$LOG_DIR"

# Bead, fencing token and claude process currently in flight, read by the
# signal handler.
CURRENT_ID=""
CURRENT_EPOCH=""
CLAUDE_PID=""

# On SIGINT/SIGTERM/SIGHUP: stop the running claude agent, release the bead we
# hold with reason "process stopped", then exit. The fencing token makes the
# release reject a claim that is no longer ours, so another worker's claim is
# never clobbered.
# `bead` has no unclaim command and `release` takes no reason, so the reason is
# written to the bead's notes first, then the bead is released.
on_signal() {
  local sig=$1
  trap - INT TERM HUP   # ignore repeated signals while cleaning up
  echo "ralph: caught SIG$sig, stopping." >&2
  if [[ -n "$CLAUDE_PID" ]]; then
    # Children first (tool subprocesses such as mvn or npm), then claude itself.
    pkill -TERM -P "$CLAUDE_PID" 2>/dev/null
    kill "$CLAUDE_PID" 2>/dev/null
    wait "$CLAUDE_PID" 2>/dev/null
    CLAUDE_PID=""
  fi
  if [[ -n "$CURRENT_ID" ]]; then
    echo "ralph: releasing $CURRENT_ID (process stopped)." >&2
    bead update "$CURRENT_ID" --notes "process stopped" >&2 || true
    if ! bead release "$CURRENT_ID" --fencing-token "$CURRENT_EPOCH" >&2; then
      echo "ralph: could not release $CURRENT_ID; release it by hand with: bead release $CURRENT_ID --fencing-token $CURRENT_EPOCH" >&2
    fi
  fi
  case "$sig" in INT) exit 130 ;; TERM) exit 143 ;; HUP) exit 129 ;; esac
}
trap 'on_signal INT' INT
trap 'on_signal TERM' TERM
trap 'on_signal HUP' HUP

for ((i = 1; i <= MAX_ITER; i++)); do
  if [[ -e "$STOP_FILE" ]]; then
    echo "ralph: stop file $STOP_FILE found, stopping."
    rm -f "$STOP_FILE"
    exit 0
  fi

  # claim prints {} when no ready bead is left; otherwise it prints
  # {"bead_id": "...", "assignee": ..., "claim_epoch": ..., "lease": ...}
  json=$(bead claim --assignee "$ASSIGNEE" --json) || { echo "ralph: bead claim failed" >&2; exit 1; }
  id=$(jq -r '.bead_id // empty' <<<"$json")
  # The fencing token for close/release: bead rejects them without it.
  epoch=$(jq -r '.claim_epoch // empty' <<<"$json")
  if [[ -z "$id" ]]; then
    echo "ralph: no ready beads left after $((i - 1)) iterations."
    exit 0
  fi

  echo "== iteration $i/$MAX_ITER: $id"
  CURRENT_ID="$id"
  CURRENT_EPOCH="$epoch"
  prompt="Work on bead $id. Run 'bead show $id' for the details. Implement it and run the relevant tests. Do not commit or push. When it is done: run 'git status --short' to list the files you modified; run: bead update $id --notes '<summary of the work, then the list of modified files>' (this is the bead's comment, so put the summary and the file list in it); then run: bead close $id --fencing-token $epoch --reason '<one-line summary>'. If you cannot finish it, run: bead update $id --notes '<why it could not be finished>', then run: bead release $id --fencing-token $epoch and stop."

  # claude runs in the background and is waited on, so a signal reaches the
  # trap while it runs.
  # shellcheck disable=SC2086
  claude -p "$prompt" $CLAUDE_ARGS --output-format text > "$LOG_DIR/$id.log" 2>&1 &
  CLAUDE_PID=$!
  rc=0
  wait "$CLAUDE_PID" || rc=$?
  CLAUDE_PID=""
  if (( rc != 0 )); then
    echo "ralph: claude exited non-zero on $id (log: $LOG_DIR/$id.log)" >&2
  fi

  # Safety net: if the agent neither closed nor released the bead, release it
  # so it does not stay stuck in in_progress.
  # `bead show --json` returns an array, so the status is at .[0].status.
  status=$(bead show "$id" --json 2>/dev/null | jq -r '.[0].status // empty')
  if [[ "$status" == "in_progress" ]]; then
    echo "ralph: $id still in_progress, releasing."
    if ! bead release "$id" --fencing-token "$epoch"; then
      echo "ralph: could not release $id; release it by hand with: bead release $id --fencing-token $epoch" >&2
    fi
  fi
  CURRENT_ID=""
  CURRENT_EPOCH=""

  # Report the outcome of this bead: its final status and the notes the agent
  # wrote (summary and modified files, see the prompt above).
  # `bead show --json` returns an array, so the record is at .[0].
  result=$(bead show "$id" --json 2>/dev/null)
  final_status=$(jq -r '.[0].status // "unknown"' <<<"$result")
  final_assignee=$(jq -r '.[0].assignee // "none"' <<<"$result")
  notes=$(jq -r '.[0].notes // empty' <<<"$result")
  echo "== result $id: status=$final_status assignee=$final_assignee"
  if [[ -n "$notes" ]]; then
    echo "   notes: $notes"
  else
    echo "   notes: (none)"
  fi
done

echo "ralph: reached MAX_ITER=$MAX_ITER."
