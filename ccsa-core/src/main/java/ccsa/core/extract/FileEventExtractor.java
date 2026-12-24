package ccsa.core.extract;

import ccsa.core.capture.CaptureLog;
import ccsa.core.context.ExtractContext;
import ccsa.core.context.NormalizedPath;
import ccsa.core.extract.FileEventRow.Confidence;
import ccsa.core.extract.FileEventRow.Kind;
import ccsa.core.extract.FileEventRow.Source;
import ccsa.core.session.LastResult;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import ccsa.core.shell.ParsedCommand;
import ccsa.core.shell.ParsedCommand.Redirect;
import ccsa.core.shell.ParsedCommand.Stage;
import ccsa.core.shell.ParsedCommand.Statement;
import ccsa.core.shell.ParsedCommand.Token;
import ccsa.core.shell.ShellCommandParser;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * E18: the files each successful tool call touched, one {@link FileEventRow} per call, path and
 * kind. The built-in rules are exact for the file tools (Read, NotebookRead, Grep, Glob, LS, Edit,
 * MultiEdit, Write, NotebookEdit). Bash commands are read by heuristics over the parsed command,
 * and the scanners among them ({@code grep}, {@code rg}, {@code find}, ...) take their paths from
 * the output. Events are ordered by time, tool use id and path. Failed calls touch nothing.
 *
 * <p>User-defined rules and YAML loading are not here; they belong to the pattern pack.
 */
public final class FileEventExtractor implements Extractor<FileEventRow> {

  public static final String ID = "E18";

  private static final Pattern NUMBERED_LINE = Pattern.compile("^\\s*\\d+\\t.*");
  private static final Pattern GREP_CONTENT = Pattern.compile("^(.+?):(\\d+)[:-]");
  private static final Pattern GREP_COUNT = Pattern.compile("^(.+):(\\d+)$");
  static final Pattern GREP_PREFIX = Pattern.compile("^(.+?):\\d+[:-]");

  /** Lines of Grep and Glob output that are messages of the tool, not results. */
  private static final Pattern GREP_NOTICE =
      Pattern.compile(
          "No (files|matches) found|Found \\d+ (files?|total occurrences?)\\b.*"
              + "|\\(Results are truncated.*\\)|\\[(Showing|Results) .*\\]");

  private static final Set<String> PATCH_WITH_ARG =
      Set.of("-p", "-i", "-o", "-d", "-D", "-B", "-r", "-F", "-g", "-V", "-Y", "-z");

  /** Options with which {@code git apply} only reports. */
  private static final Set<String> GIT_APPLY_DRY =
      Set.of("--check", "--stat", "--numstat", "--summary", "--cached");

  /** A line of {@code git apply -v}. */
  private static final Pattern APPLIED = Pattern.compile("(?m)^Applied patch (\\S+) cleanly\\.$");

  private static final Pattern EXTENSION = Pattern.compile(".*\\.[A-Za-z][A-Za-z0-9]{0,9}$");

  /** Extensions (lower case, no dot) that mark a Bash scanner token as a file name. */
  private static final Set<String> KNOWN_EXTENSIONS =
      Set.of(
          "java",
          "kt",
          "kts",
          "scala",
          "groovy",
          "py",
          "pyi",
          "rb",
          "go",
          "rs",
          "c",
          "h",
          "cc",
          "cpp",
          "cxx",
          "hpp",
          "hh",
          "cs",
          "fs",
          "swift",
          "m",
          "mm",
          "js",
          "mjs",
          "cjs",
          "ts",
          "tsx",
          "jsx",
          "vue",
          "svelte",
          "html",
          "htm",
          "css",
          "scss",
          "sass",
          "less",
          "xml",
          "xsd",
          "xsl",
          "json",
          "jsonc",
          "jsonl",
          "yaml",
          "yml",
          "toml",
          "ini",
          "cfg",
          "conf",
          "properties",
          "env",
          "md",
          "markdown",
          "rst",
          "txt",
          "adoc",
          "csv",
          "tsv",
          "sql",
          "sh",
          "bash",
          "zsh",
          "fish",
          "bat",
          "ps1",
          "gradle",
          "pom",
          "lock",
          "cmake",
          "proto",
          "thrift",
          "graphql",
          "tf",
          "hcl",
          "log",
          "patch",
          "diff",
          "ipynb",
          "r",
          "jl",
          "lua",
          "pl",
          "php",
          "ex",
          "exs",
          "erl",
          "hs",
          "ml",
          "clj",
          "el",
          "png",
          "jpg",
          "jpeg",
          "gif",
          "svg",
          "webp",
          "ico",
          "pdf");

  private static final Comparator<FileEventRow> ORDER =
      Comparator.comparing(FileEventRow::ts, Comparator.nullsLast(Comparator.naturalOrder()))
          .thenComparing(FileEventRow::toolUseId, Comparator.nullsLast(Comparator.naturalOrder()))
          .thenComparing(FileEventRow::absPath)
          .thenComparing(FileEventRow::kind);

  private static final LastResult<List<FileEventRow>> EVENTS = new LastResult<>();

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<FileEventRow> rowType() {
    return FileEventRow.class;
  }

  @Override
  public Stream<FileEventRow> extract(Session s, ExtractContext ctx) {
    // E04, E05 and the digest ask for these events again: detect the files once.
    return EVENTS.get(s, ctx, () -> events(s, ctx)).stream();
  }

  private static List<FileEventRow> events(Session s, ExtractContext ctx) {
    if (s.cwd() == null) {
      return List.of();
    }
    List<FileEventRow> out = new ArrayList<>();
    Map<String, Set<String>> indexes = new HashMap<>();
    Map<String, ToolCall> calls = new HashMap<>();
    for (ToolCall c : ToolCalls.pair(s)) {
      calls.putIfAbsent(c.toolUseId(), c);
      out.addAll(callEvents(s.id(), s.cwd(), c, ctx, indexes));
    }
    mergeCapture(out, calls, s, ctx);
    out.sort(ORDER);
    return List.copyOf(out);
  }

  /**
   * Adds the changes of the hook capture (E15) of single Bash calls, failed calls included. A hook
   * event replaces the heuristic event of the same call, path and kind. The session net change is
   * left out: it also holds what other processes did meanwhile.
   */
  private static void mergeCapture(
      List<FileEventRow> out, Map<String, ToolCall> calls, Session s, ExtractContext ctx) {
    Map<List<Object>, FileEventRow> hook = new LinkedHashMap<>();
    for (BashSideEffectRow r : new BashSideEffectExtractor().extract(s, ctx).toList()) {
      if (r.scope() != CaptureLog.Scope.CALL) {
        continue;
      }
      ToolCall call = r.toolUseId() == null ? null : calls.get(r.toolUseId());
      Kind kind = r.op() == CaptureLog.Op.DELETED ? Kind.DELETED : Kind.WRITTEN;
      FileEventRow event =
          new FileEventRow(
              r.toolUseId(),
              r.sessionId(),
              r.agentId(),
              r.absPath(),
              r.repoRelPath(),
              kind,
              Source.HOOK,
              "Bash",
              Confidence.EXACT,
              null,
              null,
              null,
              false,
              call == null ? r.ts() : call.timestamp(),
              r.entryUuid());
      hook.putIfAbsent(eventKey(event), event);
    }
    if (!hook.isEmpty()) {
      out.removeIf(e -> e.source() == Source.BASH_HEURISTIC && hook.containsKey(eventKey(e)));
      out.addAll(hook.values());
    }
  }

  private static List<Object> eventKey(FileEventRow e) {
    return Arrays.asList(e.toolUseId(), e.kind(), e.absPath());
  }

  /**
   * The file events of ONE tool call, as {@link #extract} produces them: built-in rules plus the
   * user rules of {@code ctx}. Used to re-detect files after a rule change, without the whole
   * session. The call needs its name, input, status and result.
   *
   * @param sessionId the session of the call
   * @param cwd the working directory of the session; a session without one has no file events
   */
  public static List<FileEventRow> eventsOfCall(
      String sessionId, String cwd, ToolCall call, ExtractContext ctx) {
    if (cwd == null) {
      return List.of();
    }
    List<FileEventRow> out =
        new ArrayList<>(callEvents(sessionId, cwd, call, ctx, new HashMap<>()));
    out.sort(ORDER);
    return out;
  }

  private static List<FileEventRow> callEvents(
      String sessionId,
      String cwd,
      ToolCall c,
      ExtractContext ctx,
      Map<String, Set<String>> indexes) {
    boolean failedCommand = failedCommand(c);
    if (c.name() == null
        || c.input() == null
        || c.status() != ToolCall.Status.OK && !failedCommand) {
      return List.of();
    }
    CallEvents events = new CallEvents(sessionId, cwd, c.cwdOr(cwd), c, ctx, indexes);
    events.collect();
    for (FileRule rule : ctx.fileRules()) {
      if (rule.matches(c)) {
        events.applyRule(rule);
      }
    }
    List<FileEventRow> rows = events.rows();
    if (failedCommand) {
      // what it read or listed is unsure, but it may well have changed files before failing
      rows.removeIf(e -> e.kind() != Kind.WRITTEN && e.kind() != Kind.DELETED);
    }
    return rows;
  }

  /** A Bash command that ran and ended with a non-zero exit code. */
  private static boolean failedCommand(ToolCall c) {
    return "Bash".equals(c.name())
        && c.status() == ToolCall.Status.ERROR
        && c.result() != null
        && ToolCallExtractor.payloadText(c.result().content()).startsWith("Exit code");
  }

  /** The events of one tool call, de-duplicated by kind and path (the first wins). */
  private static final class CallEvents {
    private final String sessionId;

    /** The session's cwd: the repo root of every path is looked up from it. */
    private final String sessionCwd;

    /** The call's cwd: relative paths start from it. */
    private final String cwd;

    private final ToolCall c;
    private final ExtractContext ctx;
    private final String resultText;
    private final boolean partial;
    private final Map<String, FileEventRow> events = new LinkedHashMap<>();

    /** Repo file indexes by repo root, shared by all calls of one extract run. */
    private final Map<String, Set<String>> indexes;

    CallEvents(
        String sessionId,
        String sessionCwd,
        String cwd,
        ToolCall c,
        ExtractContext ctx,
        Map<String, Set<String>> indexes) {
      this.sessionId = sessionId;
      this.sessionCwd = sessionCwd;
      this.cwd = cwd;
      this.c = c;
      this.ctx = ctx;
      this.indexes = indexes;
      this.resultText =
          c.result() == null ? "" : ToolCallExtractor.payloadText(c.result().content());
      this.partial = resultText.startsWith(ToolCallExtractor.PERSISTED_OUTPUT);
    }

    void collect() {
      switch (c.name()) {
        case "Read", "NotebookRead" ->
            read(text(c.input(), c.name().equals("Read") ? "file_path" : "notebook_path"));
        case "Grep" -> grep();
        case "Glob" -> scannedLines(resultText);
        case "LS" ->
            add(
                text(c.input(), "path"),
                null,
                Kind.SCANNED,
                Source.TOOL,
                Confidence.EXACT,
                null,
                null,
                null);
        case "Edit" -> edit(text(c.input(), "file_path"), List.of(c.input()));
        case "MultiEdit" -> edit(text(c.input(), "file_path"), editsOf(c.input()));
        case "Write" -> write(text(c.input(), "file_path"), text(c.input(), "content"));
        case "NotebookEdit" ->
            write(text(c.input(), "notebook_path"), text(c.input(), "new_source"));
        case "Bash" -> bash();
        default -> {}
      }
    }

    /** The events so far: built-in and user rules, one per path and kind. */
    List<FileEventRow> rows() {
      return new ArrayList<>(events.values());
    }

    /**
     * Adds the paths a user rule reads from this call: from the input, the output, or the
     * positional arguments of the Bash command stages. Heuristic for Bash, exact otherwise.
     */
    void applyRule(FileRule rule) {
      boolean bash = "Bash".equals(c.name());
      Source source = bash ? Source.BASH_HEURISTIC : Source.TOOL;
      Confidence confidence = bash ? Confidence.HEURISTIC : Confidence.EXACT;
      switch (rule.from()) {
        case INPUT -> {
          for (String raw : FileRules.jsonPathValues(c.input(), rule.jsonPath())) {
            ruleAdd(raw, null, rule, source, confidence);
          }
        }
        case OUTPUT -> {
          for (String raw : FileRules.outputPaths(resultText, rule.parser(), rule.regex())) {
            ruleAdd(raw, null, rule, source, confidence);
          }
        }
        case COMMAND_ARGS -> {
          if (bash) {
            String command = text(c.input(), "command");
            if (command != null) {
              commandArgs(ShellCommandParser.parse(command, cwd).statements(), rule);
            }
          }
        }
      }
    }

    private void commandArgs(List<Statement> statements, FileRule rule) {
      for (Statement st : statements) {
        for (Stage stage : st.pipeline()) {
          List<Token> cmd = stage.command();
          // Only the stages the rule's command specifier matches give paths; nested ones still
          // count.
          if (!cmd.isEmpty() && rule.commandMatches(cmd)) {
            List<String> args = new ArrayList<>();
            for (Token t : cmd.subList(rule.commandArgsStart(), cmd.size())) {
              args.add(t.text());
            }
            for (String p : positional(args)) {
              // The same unexpanded-variable check as the built-in command rules.
              if (!isUnexpanded(p)) {
                ruleAdd(p, stage.cwd(), rule, Source.BASH_HEURISTIC, Confidence.HEURISTIC);
              }
            }
          }
          if (stage.nested() != null) {
            commandArgs(stage.nested().statements(), rule);
          }
          commandArgs(stage.subshell(), rule);
        }
      }
    }

    private void ruleAdd(
        String raw, String cdBase, FileRule rule, Source source, Confidence confidence) {
      addPath(raw, cdBase, rule.kind(), source, confidence, null, null, null, rule);
    }

    private void read(String raw) {
      add(
          raw,
          null,
          Kind.READ,
          Source.TOOL,
          Confidence.EXACT,
          numberedLines(resultText),
          null,
          null);
    }

    private void grep() {
      String mode = text(c.input(), "output_mode");
      if ("content".equals(mode)) {
        Map<String, Long> counts = new LinkedHashMap<>();
        String file = singleFile(text(c.input(), "path"));
        for (String line : resultText.split("\n")) {
          if (GREP_NOTICE.matcher(line.strip()).matches()) {
            continue;
          }
          if (file != null) {
            // Matches and context lines; "--" only separates groups.
            if (!line.isBlank() && !line.equals("--")) {
              counts.merge(file, 1L, Long::sum);
            }
            continue;
          }
          Matcher m = GREP_CONTENT.matcher(line);
          if (m.find()) {
            counts.merge(m.group(1), 1L, Long::sum);
          }
        }
        for (Map.Entry<String, Long> e : counts.entrySet()) {
          add(
              e.getKey(),
              null,
              Kind.SCANNED,
              Source.TOOL,
              Confidence.EXACT,
              e.getValue(),
              null,
              null);
        }
      } else if ("count".equals(mode)) {
        for (String line : resultText.split("\n")) {
          Matcher m = GREP_COUNT.matcher(line.strip());
          if (m.matches()) {
            add(
                m.group(1),
                null,
                Kind.SCANNED,
                Source.TOOL,
                Confidence.EXACT,
                Long.parseLong(m.group(2)),
                null,
                null);
          }
        }
      } else {
        scannedLines(resultText);
      }
    }

    /**
     * The searched path when it is one file, whose content lines carry no path prefix, else null. A
     * path is taken for a file when it has a known extension and no output line starts with it.
     */
    private String singleFile(String path) {
      if (path == null || !hasKnownExtension(path)) {
        return null;
      }
      for (String line : resultText.split("\n")) {
        if (line.startsWith(path)) {
          return null;
        }
      }
      return path;
    }

    private void edit(String raw, List<JsonNode> edits) {
      long added = 0;
      long removed = 0;
      for (JsonNode e : edits) {
        long[] d = diff(text(e, "old_string"), text(e, "new_string"));
        added += d[0];
        removed += d[1];
      }
      add(raw, null, Kind.WRITTEN, Source.TOOL, Confidence.EXACT, null, added, removed);
    }

    private void write(String raw, String content) {
      add(
          raw,
          null,
          Kind.WRITTEN,
          Source.TOOL,
          Confidence.EXACT,
          null,
          (long) lineCount(content),
          0L);
    }

    /** Scanner output: one path per line. */
    private void scannedLines(String text) {
      for (String line : text.split("\n")) {
        String v = line.strip();
        if (v.isEmpty() || GREP_NOTICE.matcher(v).matches()) {
          continue;
        }
        if (partial && !looksLikePath(v)) {
          continue;
        }
        add(v, null, Kind.SCANNED, Source.TOOL, Confidence.EXACT, null, null, null);
      }
    }

    private void bash() {
      String command = text(c.input(), "command");
      if (command == null) {
        return;
      }
      ParsedCommand parsed = ShellCommandParser.parse(command, cwd);
      walk(parsed.statements());
    }

    private void walk(List<Statement> statements) {
      for (Statement st : statements) {
        for (Stage stage : st.pipeline()) {
          bashStage(stage, stage.pipeOp() == null);
          if (stage.nested() != null) {
            walk(stage.nested().statements());
          }
          walk(stage.subshell());
        }
      }
    }

    private void bashStage(Stage stage, boolean lastOfPipeline) {
      for (Redirect rd : stage.redirects()) {
        if (BashExtractor.isFileWrite(rd)) {
          bashAdd(rd.target().text(), stage.cwd(), Kind.WRITTEN);
        }
      }
      List<Token> cmd = stage.command();
      if (cmd.isEmpty()) {
        return;
      }
      String name = BashExtractor.program(cmd.get(0).text());
      List<String> args = new ArrayList<>();
      for (Token t : cmd.subList(1, cmd.size())) {
        args.add(t.text());
      }
      List<String> pos = positional(args);
      switch (name) {
        case "sed" -> {
          BashExtractor.SedArgs sed = BashExtractor.sedArgs(args);
          bashAll(sed.files(), stage, sed.inPlace() ? Kind.WRITTEN : Kind.READ);
        }
        case "tee", "touch" -> bashAll(pos, stage, Kind.WRITTEN);
        case "patch" -> patch(args, stage);
        case "cp" -> bashLast(pos, stage, Kind.WRITTEN);
        case "mv" -> {
          bashAll(pos.isEmpty() ? List.of() : pos.subList(0, pos.size() - 1), stage, Kind.DELETED);
          bashLast(pos, stage, Kind.WRITTEN);
        }
        case "rm" -> bashAll(pos, stage, Kind.DELETED);
        case "git" -> {
          if (!args.isEmpty() && args.get(0).equals("rm")) {
            bashAll(positional(args.subList(1, args.size())), stage, Kind.DELETED);
          } else if (!args.isEmpty()
              && (args.get(0).equals("ls-files") || args.get(0).equals("grep"))) {
            scanStage(lastOfPipeline, stage, false);
          } else if (!args.isEmpty() && args.get(0).equals("apply")) {
            gitApply(args.subList(1, args.size()), stage);
          }
        }
        case "cat", "bat", "less", "wc", "diff" -> bashAll(pos, stage, Kind.READ);
        case "head", "tail" -> bashAll(headTailFiles(args), stage, Kind.READ);
        case "jq" ->
            bashAll(pos.size() > 1 ? pos.subList(1, pos.size()) : List.of(), stage, Kind.READ);
        case "grep", "rg", "ag", "find", "fd" -> scanStage(lastOfPipeline, stage, false);
        case "ls" -> scanStage(lastOfPipeline, stage, true);
        default -> {}
      }
    }

    /**
     * {@code patch [options] [original [patchfile]]}: the original is written, the patch file is
     * read. Without an original, the files are those named by a heredoc patch.
     */
    private void patch(List<String> args, Stage stage) {
      List<String> words = new ArrayList<>();
      String patchFile = null;
      String output = null;
      int strip = -1;
      for (int i = 0; i < args.size(); i++) {
        String a = args.get(i);
        if (a.equals("--dry-run")) {
          return;
        }
        if (PATCH_WITH_ARG.contains(a) && i + 1 < args.size()) {
          String value = args.get(++i);
          if (a.equals("-o")) {
            output = value;
          } else if (a.equals("-i")) {
            patchFile = value;
          } else if (a.equals("-p")) {
            strip = number(value);
          }
        } else if (a.startsWith("-p")) {
          strip = number(a.substring(2));
        } else if (!a.startsWith("-")) {
          words.add(a);
        }
      }
      if (patchFile == null && words.size() > 1) {
        patchFile = words.get(1);
      }
      if (patchFile != null) {
        bashAdd(patchFile, stage.cwd(), Kind.READ);
      }
      if (output != null) {
        bashAdd(output, stage.cwd(), Kind.WRITTEN);
      } else if (!words.isEmpty()) {
        bashAdd(words.get(0), stage.cwd(), Kind.WRITTEN);
      } else {
        patchedFiles(stage, strip, stage.cwd());
      }
    }

    /**
     * {@code git apply}: the patch is usually a file whose content the transcript does not hold, so
     * the files are known only from a heredoc patch or from the output of {@code -v}. Their paths
     * start at the repo root.
     */
    private void gitApply(List<String> args, Stage stage) {
      boolean writes = args.stream().noneMatch(GIT_APPLY_DRY::contains) || args.contains("--apply");
      if (!writes) {
        return;
      }
      String root = ctx.repoRoots().repoRoot(sessionCwd);
      patchedFiles(stage, 1, root);
      Matcher m = APPLIED.matcher(resultText);
      while (m.find()) {
        bashAdd(m.group(1), root, Kind.WRITTEN);
      }
    }

    /** The files of a unified diff given as a heredoc, with {@code strip} leading dirs removed. */
    private void patchedFiles(Stage stage, int strip, String base) {
      for (Redirect rd : stage.redirects()) {
        if (rd.heredocBody() == null) {
          continue;
        }
        String old = null;
        for (String line : rd.heredocBody().split("\n")) {
          if (line.startsWith("--- ")) {
            old = line.substring(4).split("\t")[0];
          } else if (line.startsWith("+++ ") && old != null) {
            String name = line.substring(4).split("\t")[0];
            boolean deleted = name.equals("/dev/null");
            String path = stripDirs(deleted ? old : name, strip);
            bashAdd(path, base, deleted ? Kind.DELETED : Kind.WRITTEN);
            old = null;
          }
        }
      }
    }

    /** As {@code -pN}; without it, {@code patch} keeps the base name only. */
    private static String stripDirs(String path, int strip) {
      if (strip < 0) {
        return path.startsWith("a/") || path.startsWith("b/") ? path.substring(2) : path;
      }
      String out = path;
      for (int i = 0; i < strip && out.indexOf('/') >= 0; i++) {
        out = out.substring(out.indexOf('/') + 1);
      }
      return out;
    }

    private static int number(String s) {
      return s.matches("\\d{1,3}") ? Integer.parseInt(s) : -1;
    }

    /** Scanner output of a command that ends its pipeline: one path per line, or per token. */
    private void scanStage(boolean lastOfPipeline, Stage stage, boolean tokens) {
      if (!lastOfPipeline) {
        return;
      }
      for (String line : resultText.split("\n")) {
        if (tokens) {
          for (String tok : line.strip().split("\\s+")) {
            bashScanned(tok, stage);
          }
          continue;
        }
        String v = line.strip();
        Matcher m = GREP_PREFIX.matcher(v);
        bashScanned(m.find() ? m.group(1) : v, stage);
      }
    }

    /**
     * A scanner token is kept when it is path-shaped and either has a known file extension or is an
     * existing path under the session's repository. The index is read on first need.
     */
    private boolean scannerTokenKept(String raw, String cdBase) {
      if (hasKnownExtension(raw)) {
        return true;
      }
      NormalizedPath np = ctx.normalizePath(raw, cwd, cdBase, sessionCwd);
      String root = ctx.repoRoots().repoRoot(sessionCwd);
      return indexes.computeIfAbsent(root, ctx.repoFiles()).contains(np.absolute());
    }

    private void bashScanned(String raw, Stage stage) {
      if (raw.isEmpty() || !isPathShaped(raw) || !scannerTokenKept(raw, stage.cwd())) {
        return;
      }
      // Scanner output names real files, so it is not subject to the unexpanded-variable check.
      add(
          raw,
          stage.cwd(),
          Kind.SCANNED,
          Source.BASH_HEURISTIC,
          Confidence.HEURISTIC,
          null,
          null,
          null);
    }

    private void bashAll(List<String> paths, Stage stage, Kind kind) {
      for (String p : paths) {
        bashAdd(p, stage.cwd(), kind);
      }
    }

    private void bashLast(List<String> paths, Stage stage, Kind kind) {
      if (paths.size() >= 2) {
        bashAdd(paths.get(paths.size() - 1), stage.cwd(), kind);
      }
    }

    /**
     * Adds a path taken from the command text. A target that still holds an unexpanded shell
     * variable or command substitution ({@code $P/program/x.java}, {@code $F}, a backtick) cannot
     * be resolved statically, so it is dropped rather than recorded as a path.
     */
    private void bashAdd(String raw, String cdBase, Kind kind) {
      if (isUnexpanded(raw)) {
        return;
      }
      add(raw, cdBase, kind, Source.BASH_HEURISTIC, Confidence.HEURISTIC, null, null, null);
    }

    /** Adds one event for a path, unless the path is empty, /dev/null, or already seen. */
    private void add(
        String raw,
        String cdBase,
        Kind kind,
        Source source,
        Confidence confidence,
        Long lines,
        Long added,
        Long removed) {
      addPath(raw, cdBase, kind, source, confidence, lines, added, removed, null);
    }

    /** As {@link #add}; a user rule's filters, when given, drop the paths they exclude. */
    private void addPath(
        String raw,
        String cdBase,
        Kind kind,
        Source source,
        Confidence confidence,
        Long lines,
        Long added,
        Long removed,
        FileRule rule) {
      if (raw == null || raw.isBlank() || raw.equals("/dev/null") || raw.equals("-")) {
        return;
      }
      NormalizedPath np = ctx.normalizePath(raw, cwd, cdBase, sessionCwd);
      if (rule != null && !rule.keeps(np)) {
        return;
      }
      String key = kind + "|" + np.absolute();
      if (events.containsKey(key)) {
        return;
      }
      events.put(
          key,
          new FileEventRow(
              c.toolUseId(),
              sessionId,
              c.agentId(),
              np.absolute(),
              np.repoRelative(),
              kind,
              source,
              c.name(),
              confidence,
              lines,
              added,
              removed,
              partial,
              c.timestamp(),
              c.entryUuid()));
    }

    /** Head and tail skip the numbers that follow {@code -n} and {@code -c}. */
    private static List<String> headTailFiles(List<String> args) {
      List<String> out = new ArrayList<>();
      for (int i = 0; i < args.size(); i++) {
        String a = args.get(i);
        if (a.equals("-n") || a.equals("-c")) {
          i++;
        } else if (!a.startsWith("-")) {
          out.add(a);
        }
      }
      return out;
    }
  }

  /** True when a command-text path holds a shell variable reference or a backtick. */
  static boolean isUnexpanded(String raw) {
    return raw.indexOf('$') >= 0 || raw.indexOf('`') >= 0;
  }

  /** The non-option words of a command, quoted or not. */
  static List<String> positional(List<String> args) {
    List<String> out = new ArrayList<>();
    for (String a : args) {
      if (!a.startsWith("-") || a.equals("-")) {
        out.add(a);
      }
    }
    return out;
  }

  /** Number of lines of a text; a last line without a newline counts. */
  static int lineCount(String text) {
    if (text == null || text.isEmpty()) {
      return 0;
    }
    int n = 0;
    for (int i = 0; i < text.length(); i++) {
      if (text.charAt(i) == '\n') {
        n++;
      }
    }
    return text.endsWith("\n") ? n : n + 1;
  }

  /**
   * Line-diff counts of an edit: {@code [added, removed]}, as multisets of lines. Lines that occur
   * in both texts are neither added nor removed.
   */
  static long[] diff(String oldText, String newText) {
    List<String> oldLines = lines(oldText);
    List<String> newLines = lines(newText);
    Map<String, Integer> remaining = new HashMap<>();
    for (String l : oldLines) {
      remaining.merge(l, 1, Integer::sum);
    }
    long added = 0;
    long matched = 0;
    for (String l : newLines) {
      Integer left = remaining.get(l);
      if (left != null && left > 0) {
        remaining.put(l, left - 1);
        matched++;
      } else {
        added++;
      }
    }
    return new long[] {added, oldLines.size() - matched};
  }

  private static List<String> lines(String text) {
    List<String> out = new ArrayList<>();
    if (text == null || text.isEmpty()) {
      return out;
    }
    for (String l : text.split("\n", -1)) {
      out.add(l);
    }
    if (text.endsWith("\n")) {
      out.remove(out.size() - 1);
    }
    return out;
  }

  /** Lines of a Read result in {@code cat -n} form, or null when there are none. */
  static Long numberedLines(String text) {
    long n = 0;
    for (String line : text.split("\n")) {
      if (NUMBERED_LINE.matcher(line).matches()) {
        n++;
      }
    }
    return n == 0 ? null : n;
  }

  /** A token that looks like a path: path-shaped, and a slash or a file extension. */
  static boolean looksLikePath(String token) {
    return isPathShaped(token) && (token.contains("/") || EXTENSION.matcher(token).matches());
  }

  /** The structural checks of a path token: no whitespace or shell syntax, not an option. */
  static boolean isPathShaped(String token) {
    if (token.isEmpty() || token.length() > 4096 || token.startsWith("-")) {
      return false;
    }
    if (token.chars().anyMatch(Character::isWhitespace)) {
      return false;
    }
    if (token.chars().anyMatch(c -> "<>\"'`|()*".indexOf(c) >= 0)) {
      return false;
    }
    if (token.matches("[/.]+") || ",;:!?.".indexOf(token.charAt(token.length() - 1)) >= 0) {
      return false;
    }
    return true;
  }

  /** Whether the last name of a path has an extension in {@link #KNOWN_EXTENSIONS}. */
  static boolean hasKnownExtension(String token) {
    String name = token.substring(token.lastIndexOf('/') + 1);
    int dot = name.lastIndexOf('.');
    return dot > 0 && KNOWN_EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
  }

  private static List<JsonNode> editsOf(JsonNode input) {
    List<JsonNode> out = new ArrayList<>();
    JsonNode edits = input == null ? null : input.get("edits");
    if (edits != null && edits.isArray()) {
      edits.forEach(out::add);
    }
    return out;
  }

  private static String text(JsonNode in, String field) {
    if (in == null) {
      return null;
    }
    JsonNode v = in.get(field);
    return v != null && v.isTextual() ? v.asText() : null;
  }
}
