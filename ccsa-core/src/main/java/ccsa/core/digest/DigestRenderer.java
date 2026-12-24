package ccsa.core.digest;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.BashCallRow;
import ccsa.core.extract.BashExtractor;
import ccsa.core.extract.ErrorEventExtractor;
import ccsa.core.extract.ErrorEventRow;
import ccsa.core.extract.ModifiedFileRow;
import ccsa.core.extract.ModifiedFilesExtractor;
import ccsa.core.extract.PlanExtractor;
import ccsa.core.extract.PlanRow;
import ccsa.core.extract.PromptExtractor;
import ccsa.core.extract.PromptRow;
import ccsa.core.extract.SessionSummaryExtractor;
import ccsa.core.extract.SessionSummaryRow;
import ccsa.core.extract.TaskEventRow;
import ccsa.core.extract.TaskTimelineExtractor;
import ccsa.core.extract.TodoCrossCheck;
import ccsa.core.extract.ToolCallExtractor;
import ccsa.core.extract.ToolCallRow;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.text.Texts;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The fact digest of one session (E14): a compact handoff that can be pasted into a new session.
 *
 * <p>Built from the rows of E01 (header), E08 (prompts), E04 (modified files), E06 (Bash commands),
 * E07 (errors and interrupts), E09 (final task states, and the {@code todos/} cross-check when the
 * context carries todo files), E03 (tool calls, for open items) and E11 (accepted plans; a long one
 * is given as its head and a reference). Output is deterministic: no wall-clock time, stable
 * ordering, and fixed caps with "(+N more)" counts when a section is truncated.
 */
public final class DigestRenderer {

  /** The output formats. */
  public enum Format {
    /** Markdown for pasting into a session. */
    MD,
    /** JSON with a stable key order. */
    JSON
  }

  static final int GOAL_MAX = 300;
  static final int PROMPT_MAX = 200;
  static final int COMMAND_MAX = 200;
  static final int ERROR_MAX = 200;
  static final int LAST_PROMPTS = 3;
  static final int FILES_CAP = 40;
  static final int COMMANDS_CAP = 20;
  static final int FAILED_COMMANDS_CAP = 10;
  static final int ERRORS_CAP = 20;
  static final int TASKS_CAP = 30;
  static final int PLANS_CAP = 3;

  /** A longer plan is given as its first characters and a reference to the whole of it. */
  static final int PLAN_MAX = 2000;

  static final int PLAN_HEAD = 300;

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private DigestRenderer() {}

  /**
   * Renders the digest of one session.
   *
   * @param session the assembled session
   * @param ctx the extract context (repo roots, paths, clock)
   * @param format the output format
   * @return the digest; Markdown ends with a newline, JSON is pretty-printed without one
   */
  public static String render(Session session, ExtractContext ctx, Format format) {
    Objects.requireNonNull(session, "session");
    Objects.requireNonNull(ctx, "ctx");
    Objects.requireNonNull(format, "format");
    Digest d = Digest.build(session, ctx);
    return switch (format) {
      case MD -> d.toMarkdown();
      case JSON -> d.toJson();
    };
  }

  /** The collected sections, before rendering. */
  private record Digest(
      SessionSummaryRow header,
      String goal,
      List<PromptRow> lastPrompts,
      List<ModifiedFileRow> files,
      int heuristicFiles,
      List<Command> commands,
      int distinctCommands,
      List<ErrorEventRow> errors,
      List<TaskEventRow> tasks,
      List<TodoCrossCheck.Mismatch> todoMismatches,
      String todoCheckError,
      List<String> openItems,
      List<PlanRow> plans) {

    static Digest build(Session session, ExtractContext ctx) {
      SessionSummaryRow header =
          new SessionSummaryExtractor().extract(session, ctx).findFirst().orElse(null);

      List<PromptRow> prompts =
          new PromptExtractor().extract(session, ctx).filter(Digest::isUserPrompt).toList();
      String goal = prompts.isEmpty() ? null : head(prompts.get(0).text(), GOAL_MAX);
      List<PromptRow> last =
          prompts.size() <= 1
              ? List.of()
              : prompts.subList(Math.max(1, prompts.size() - LAST_PROMPTS), prompts.size());

      List<ModifiedFileRow> allFiles = new ModifiedFilesExtractor().extract(session, ctx).toList();
      List<ModifiedFileRow> files = allFiles.stream().filter(f -> !f.heuristicOnly()).toList();
      int heuristicFiles = allFiles.size() - files.size();

      List<BashCallRow> bash = new BashExtractor().extract(session, ctx).toList();
      List<Command> commands = commands(bash);
      int distinct = commands.size();
      List<Command> shown = selectCommands(commands);

      List<ErrorEventRow> errors = new ErrorEventExtractor().extract(session, ctx).toList();

      List<ToolCallRow> calls = new ToolCallExtractor().extract(session, ctx).toList();

      List<TaskEventRow> allTasks = new TaskTimelineExtractor().extract(session, ctx).toList();
      List<TaskEventRow> finalTasks = allTasks.stream().filter(TaskEventRow::isFinal).toList();
      List<TodoCrossCheck.Mismatch> mismatches = List.of();
      String checkError = null;
      if (!ctx.todoFiles().isEmpty()) {
        try {
          mismatches = TodoCrossCheck.check(allTasks, ctx.todoFiles());
        } catch (IOException e) {
          checkError = e.getMessage();
        }
      }

      return new Digest(
          header,
          goal,
          last,
          files,
          heuristicFiles,
          shown,
          distinct,
          errors,
          finalTasks,
          mismatches,
          checkError,
          openItems(calls),
          new PlanExtractor().extract(session, ctx).filter(PlanRow::accepted).toList());
    }

    static boolean isUserPrompt(PromptRow p) {
      return p.agentId() == null
          && !p.isMeta()
          && !p.isCommand()
          && !p.isSystemReminder()
          && !p.isCompactSummary()
          && !p.text().isBlank();
    }

    /** Distinct commands in first-occurrence order, with counts and whether any run failed. */
    static List<Command> commands(List<BashCallRow> bash) {
      Map<String, Command> byText = new LinkedHashMap<>();
      for (int i = 0; i < bash.size(); i++) {
        BashCallRow r = bash.get(i);
        byText.merge(
            r.command(),
            new Command(r.command(), r.agentId(), i, i, 1, r.isError()),
            Command::plus);
      }
      return new ArrayList<>(byText.values());
    }

    /**
     * The commands to show: every failed command (most recent {@link #FAILED_COMMANDS_CAP}) and the
     * most recent ones, kept in first-occurrence order and capped at {@link #COMMANDS_CAP}.
     */
    static List<Command> selectCommands(List<Command> all) {
      List<Command> byRecency = new ArrayList<>(all);
      byRecency.sort((a, b) -> Integer.compare(b.lastIndex(), a.lastIndex()));
      Set<Command> chosen = new HashSet<>();
      int failedTaken = 0;
      for (Command c : byRecency) {
        if (c.failed() && failedTaken < FAILED_COMMANDS_CAP) {
          chosen.add(c);
          failedTaken++;
        }
      }
      for (Command c : byRecency) {
        if (chosen.size() >= COMMANDS_CAP) {
          break;
        }
        chosen.add(c);
      }
      List<Command> out = new ArrayList<>();
      for (Command c : all) {
        if (chosen.contains(c)) {
          out.add(c);
        }
      }
      return out;
    }

    /**
     * Open items: when the last tool call that did not succeed comes after the last successful one,
     * that call is unresolved. Only the most recent unresolved call is reported.
     */
    static List<String> openItems(List<ToolCallRow> calls) {
      int lastOk = -1;
      int lastBad = -1;
      for (int i = 0; i < calls.size(); i++) {
        if (calls.get(i).status() == ToolCall.Status.OK) {
          lastOk = i;
        } else {
          lastBad = i;
        }
      }
      if (lastBad < 0 || lastBad < lastOk) {
        return List.of();
      }
      ToolCallRow r = calls.get(lastBad);
      String detail = r.errorHead() == null ? "no error text" : head(r.errorHead(), ERROR_MAX);
      return List.of(
          "Unresolved: " + r.tool() + " " + r.status().name().toLowerCase() + " — " + detail);
    }

    String toMarkdown() {
      StringBuilder sb = new StringBuilder();
      sb.append("# Session digest: ");
      sb.append(header == null ? "" : header.sessionId()).append('\n');
      if (header != null) {
        appendHeader(sb);
      }
      sb.append('\n').append("## Goal\n");
      sb.append(goal == null ? "- none\n" : "> " + goal + "\n");

      sb.append("\n## Last prompts\n");
      if (lastPrompts.isEmpty()) {
        sb.append("- none\n");
      }
      for (PromptRow p : lastPrompts) {
        sb.append("- ").append(head(p.text(), PROMPT_MAX)).append('\n');
      }

      sb.append("\n## Files changed\n");
      if (files.isEmpty() && heuristicFiles == 0) {
        sb.append("- none\n");
      }
      for (ModifiedFileRow f : files.subList(0, Math.min(FILES_CAP, files.size()))) {
        sb.append("- ")
            .append(f.repoRelPath())
            .append(" — ")
            .append(f.op())
            .append(", ")
            .append(f.editCount())
            .append(" edit(s), +")
            .append(f.linesAdded())
            .append(" -")
            .append(f.linesRemoved());
        if (f.failed()) {
          sb.append(", some writes failed");
        }
        if (f.agentId() != null) {
          sb.append(" (agent ").append(f.agentId()).append(')');
        }
        sb.append('\n');
      }
      if (files.size() > FILES_CAP) {
        sb.append("- (+").append(files.size() - FILES_CAP).append(" more)\n");
      }
      if (heuristicFiles > 0) {
        sb.append("- (")
            .append(heuristicFiles)
            .append(" path(s) only guessed from Bash commands, not listed)\n");
      }

      sb.append("\n## Commands run\n");
      if (commands.isEmpty()) {
        sb.append("- none\n");
      }
      for (Command c : commands) {
        sb.append("- `").append(displayCommand(c.command())).append('`');
        if (c.count() > 1) {
          sb.append(" (×").append(c.count()).append(')');
        }
        if (c.failed()) {
          sb.append(" — FAILED");
        }
        sb.append('\n');
      }
      if (distinctCommands > commands.size()) {
        sb.append("- (+").append(distinctCommands - commands.size()).append(" more)\n");
      }

      sb.append("\n## Errors and interrupts\n");
      if (errors.isEmpty()) {
        sb.append("- none\n");
      }
      List<ErrorEventRow> shownErrors = lastErrors(errors);
      if (errors.size() > shownErrors.size()) {
        sb.append("- (+").append(errors.size() - shownErrors.size()).append(" earlier)\n");
      }
      for (ErrorEventRow e : shownErrors) {
        sb.append("- ").append(e.kind());
        if (e.tool() != null) {
          sb.append(' ').append(e.tool());
        }
        if (e.ts() != null) {
          sb.append(" @ ").append(e.ts());
        }
        if (e.messageHead() != null) {
          sb.append(": ").append(head(e.messageHead(), ERROR_MAX));
        }
        sb.append('\n');
      }

      sb.append("\n## Tasks\n");
      if (tasks.isEmpty() && todoMismatches.isEmpty() && todoCheckError == null) {
        sb.append("- none\n");
      }
      for (TaskEventRow t : tasks.subList(0, Math.min(TASKS_CAP, tasks.size()))) {
        sb.append("- [").append(t.status()).append("] ").append(orNa(taskName(t)));
        sb.append(" (").append(t.source().name().toLowerCase()).append(')');
        if (t.agentId() != null) {
          sb.append(" (agent ").append(t.agentId()).append(')');
        }
        sb.append('\n');
      }
      if (tasks.size() > TASKS_CAP) {
        sb.append("- (+").append(tasks.size() - TASKS_CAP).append(" more)\n");
      }
      for (TodoCrossCheck.Mismatch m : todoMismatches) {
        sb.append("- MISMATCH todos/ ")
            .append(head(m.taskKey(), ERROR_MAX))
            .append(": transcript ")
            .append(orNa(m.transcriptStatus()))
            .append(", file ")
            .append(orNa(m.fileStatus()))
            .append('\n');
      }
      if (todoCheckError != null) {
        sb.append("- todos/ cross-check failed: ")
            .append(head(todoCheckError, ERROR_MAX))
            .append('\n');
      }

      appendPlans(sb);

      sb.append("\n## Open items\n");
      if (openItems.isEmpty()) {
        sb.append("- none\n");
      }
      for (String item : openItems) {
        sb.append("- ").append(item).append('\n');
      }
      return sb.toString();
    }

    private void appendHeader(StringBuilder sb) {
      sb.append("\n- Project: ").append(orNa(header.project()));
      sb.append("\n- Working directory: ").append(orNa(header.cwd()));
      sb.append(" (repo root: ").append(orNa(header.repoRoot())).append(')');
      sb.append("\n- Branch: ").append(orNa(header.gitBranch()));
      if (!header.gitBranches().isEmpty()) {
        sb.append(" (all: ").append(String.join(", ", header.gitBranches())).append(')');
      }
      sb.append("\n- Started: ").append(orNa(header.start()));
      sb.append(" · Ended: ").append(orNa(header.end()));
      sb.append(" · Duration ms: ").append(orNa(header.durationMs()));
      sb.append("\n- Models: ").append(String.join(", ", header.models()));
      sb.append("\n- Claude Code: ").append(orNa(header.ccVersion()));
      sb.append("\n- Resumed from: ").append(orNa(header.parentSessionId()));
      sb.append("\n- Subagents: ").append(header.subagentCount());
      sb.append(" · Turns: ").append(header.turns());
      sb.append(" · User prompts: ").append(header.userPrompts());
      sb.append(" · Tool calls: ").append(header.toolCalls());
      sb.append("\n- Tokens: input ")
          .append(header.inputTokens())
          .append(", output ")
          .append(header.outputTokens())
          .append(", cache read ")
          .append(header.cacheReadTokens())
          .append(", cache creation ")
          .append(header.cacheCreationTokens());
      if (header.title() != null) {
        sb.append("\n- Title: ").append(header.title());
      }
      sb.append('\n');
    }

    String toJson() {
      Map<String, Object> root = new LinkedHashMap<>();
      if (header != null) {
        root.put("sessionId", header.sessionId());
        root.put("project", header.project());
        root.put("cwd", header.cwd());
        root.put("repoRoot", header.repoRoot());
        root.put("gitBranch", header.gitBranch());
        root.put("gitBranches", header.gitBranches());
        root.put("start", str(header.start()));
        root.put("end", str(header.end()));
        root.put("durationMs", header.durationMs());
        root.put("models", header.models());
        root.put("turns", header.turns());
        root.put("userPrompts", header.userPrompts());
        root.put("toolCalls", header.toolCalls());
        root.put("title", header.title());
        root.put("ccVersion", header.ccVersion());
        root.put("ccVersions", header.ccVersions());
        root.put("resumed", header.isResumed());
        root.put("parentSessionId", header.parentSessionId());
        root.put("subagentCount", header.subagentCount());
        Map<String, Object> tokens = new LinkedHashMap<>();
        tokens.put("input", header.inputTokens());
        tokens.put("output", header.outputTokens());
        tokens.put("cacheRead", header.cacheReadTokens());
        tokens.put("cacheCreation", header.cacheCreationTokens());
        root.put("tokens", tokens);
      }
      root.put("goal", goal);
      List<String> prompts = new ArrayList<>();
      for (PromptRow p : lastPrompts) {
        prompts.add(head(p.text(), PROMPT_MAX));
      }
      root.put("lastPrompts", prompts);

      List<Object> fileItems = new ArrayList<>();
      for (ModifiedFileRow f : files.subList(0, Math.min(FILES_CAP, files.size()))) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("repoRelPath", f.repoRelPath());
        m.put("absPath", f.absPath());
        m.put("op", f.op().name());
        m.put("editCount", f.editCount());
        m.put("failed", f.failed());
        m.put("linesAdded", f.linesAdded());
        m.put("linesRemoved", f.linesRemoved());
        m.put("agentId", f.agentId());
        fileItems.add(m);
      }
      root.put("filesChanged", section(files.size(), fileItems));
      root.put("heuristicOnlyFilesHidden", heuristicFiles);

      List<Object> commandItems = new ArrayList<>();
      for (Command c : commands) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("command", Texts.head(c.command(), COMMAND_MAX));
        m.put("count", c.count());
        m.put("failed", c.failed());
        m.put("agentId", c.agentId());
        commandItems.add(m);
      }
      root.put("commands", section(distinctCommands, commandItems));

      List<Object> errorItems = new ArrayList<>();
      for (ErrorEventRow e : lastErrors(errors)) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", e.kind().name());
        m.put("tool", e.tool());
        m.put("ts", str(e.ts()));
        m.put("message", e.messageHead() == null ? null : head(e.messageHead(), ERROR_MAX));
        m.put("agentId", e.agentId());
        errorItems.add(m);
      }
      root.put("errors", section(errors.size(), errorItems));

      List<Object> taskItems = new ArrayList<>();
      for (TaskEventRow t : tasks.subList(0, Math.min(TASKS_CAP, tasks.size()))) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", t.source().name());
        m.put("taskKey", t.taskKey());
        m.put("title", t.title());
        m.put("status", t.status());
        m.put("agentId", t.agentId());
        taskItems.add(m);
      }
      root.put("tasks", section(tasks.size(), taskItems));
      List<Object> mismatchItems = new ArrayList<>();
      for (TodoCrossCheck.Mismatch m : todoMismatches) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("taskKey", m.taskKey());
        item.put("transcriptStatus", m.transcriptStatus());
        item.put("fileStatus", m.fileStatus());
        item.put("agentId", m.agentId());
        mismatchItems.add(item);
      }
      root.put("todoMismatches", section(todoMismatches.size(), mismatchItems));
      root.put("todoCheckError", todoCheckError);
      root.put("plans", section(plans.size(), planItems()));
      root.put("openItems", openItems);
      try {
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
      } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
        throw new IllegalStateException("digest JSON failed", e);
      }
    }

    /** The most recent accepted plans. */
    private List<PlanRow> lastPlans() {
      return plans.subList(Math.max(0, plans.size() - PLANS_CAP), plans.size());
    }

    private static boolean isShort(PlanRow p) {
      return p.planText() != null && p.planText().length() <= PLAN_MAX;
    }

    /** Where to read the whole plan. */
    private static String reference(PlanRow p) {
      return p.planFile() != null ? p.planFile() : "entry " + p.entryUuid();
    }

    private void appendPlans(StringBuilder sb) {
      sb.append("\n## Accepted plans\n");
      if (plans.isEmpty()) {
        sb.append("- none\n");
      }
      if (plans.size() > PLANS_CAP) {
        sb.append("- (+").append(plans.size() - PLANS_CAP).append(" earlier)\n");
      }
      for (PlanRow p : lastPlans()) {
        sb.append("- ").append(orNa(p.ts()));
        if (isShort(p)) {
          sb.append('\n');
          p.planText().strip().lines().forEach(l -> sb.append("  > ").append(l).append('\n'));
        } else {
          if (p.planText() != null) {
            sb.append(": ").append(head(p.planText(), PLAN_HEAD));
          }
          sb.append(" (full plan: ").append(reference(p)).append(")\n");
        }
      }
    }

    private List<Object> planItems() {
      List<Object> items = new ArrayList<>();
      for (PlanRow p : lastPlans()) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ts", str(p.ts()));
        m.put("agentId", p.agentId());
        String text = p.planText();
        m.put("text", text == null || isShort(p) ? text : head(text, PLAN_HEAD));
        m.put("reference", isShort(p) ? null : reference(p));
        items.add(m);
      }
      return items;
    }

    /** The task title, or its key when the title is unknown. */
    private static String taskName(TaskEventRow t) {
      String name = t.title() != null ? t.title() : t.taskKey();
      return name == null ? null : head(name, ERROR_MAX);
    }

    private static List<ErrorEventRow> lastErrors(List<ErrorEventRow> all) {
      return all.subList(Math.max(0, all.size() - ERRORS_CAP), all.size());
    }

    private static Map<String, Object> section(int total, List<Object> shown) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("total", total);
      m.put("shown", shown);
      return m;
    }
  }

  /** One distinct command with its occurrences, indexed by position in the Bash ledger. */
  private record Command(
      String command, String agentId, int firstIndex, int lastIndex, int count, boolean failed) {

    Command plus(Command later) {
      return new Command(
          command,
          agentId,
          firstIndex,
          Math.max(lastIndex, later.lastIndex),
          count + later.count,
          failed || later.failed);
    }
  }

  static String displayCommand(String command) {
    String oneLine = command.replaceAll("\\s+", " ").replace('`', '\'').strip();
    return head(oneLine, COMMAND_MAX);
  }

  /** The first {@code max} code points of the text, with whitespace runs collapsed. */
  static String head(String text, int max) {
    String oneLine = text.replaceAll("\\s+", " ").strip();
    if (oneLine.codePointCount(0, oneLine.length()) <= max) {
      return oneLine;
    }
    int end = oneLine.offsetByCodePoints(0, max);
    return oneLine.substring(0, end) + "…";
  }

  private static String orNa(Object v) {
    return v == null ? "n/a" : v.toString();
  }

  private static String str(Object v) {
    return v == null ? null : v.toString();
  }
}
