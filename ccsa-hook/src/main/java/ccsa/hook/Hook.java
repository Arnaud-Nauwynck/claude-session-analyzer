package ccsa.hook;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.stream.Stream;

/**
 * Claude Code hook recording the files each Bash call changed, which the transcript does not show.
 *
 * <p>Register it for {@code PreToolUse}, {@code PostToolUse} and {@code PostToolUseFailure} (a
 * failing command changes files too) with matcher {@code Bash}, and for {@code SessionStart} and
 * {@code SessionEnd}. It reads the hook JSON on stdin, writes nothing to stdout and always exits 0.
 * Under {@code $CCSA_HOME} (else {@code ~/.ccsa}):
 *
 * <ul>
 *   <li>{@code capture/<sessionId>.jsonl}: the capture log. Lines of kind {@code change} (one per
 *       path changed by a Bash call), {@code timing} (one per Bash call) and {@code session-change}
 *       (net change between session start and end).
 *   <li>{@code capture/state/<sessionId>/}: snapshots awaiting their counterpart.
 *   <li>{@code capture/exclude}: optional, one glob per line of paths to ignore, relative to the
 *       repository root (outside git, to the working directory).
 *   <li>{@code capture/hook.log}: errors.
 * </ul>
 *
 * <p>Known limits: gitignored paths are unseen in git mode; writes outside the session's working
 * directory are excluded; outside git, {@code .git} and {@code node_modules} are skipped and at
 * most {@value Snapshot#MAX_SCANNED_FILES} files are compared; a command running in the background
 * is only seen by the session net change; commands running in parallel may each be credited with
 * the other's writes; the cost is two {@code git status} per Bash call.
 */
public final class Hook {
  private static final String SESSION_STATE = "session.json";

  private final Path home;
  private final Path capture;

  private Hook(Path ccsaHome) throws IOException {
    Files.createDirectories(ccsaHome.resolve("capture"));
    this.home = ccsaHome.toRealPath();
    this.capture = home.resolve("capture");
  }

  public static void main(String[] args) {
    try {
      String configured = System.getenv("CCSA_HOME");
      Path home =
          configured == null || configured.isBlank()
              ? Path.of(System.getProperty("user.home"), ".ccsa")
              : Path.of(configured).toAbsolutePath();
      run(new String(System.in.readAllBytes(), StandardCharsets.UTF_8), home);
    } catch (Throwable e) {
      // nothing may reach Claude Code, not even from a failure to log
    }
    System.exit(0);
  }

  /** Handles one hook event; failures go to the log file, never to the caller. */
  static void run(String input, Path ccsaHome) throws IOException {
    Hook hook = new Hook(ccsaHome);
    try {
      hook.handle(Json.parseObject(input));
    } catch (IOException | RuntimeException e) {
      hook.log(e);
    }
  }

  private void handle(Map<?, ?> event) throws IOException {
    long start = System.nanoTime();
    String sessionId = string(event, "session_id");
    String name = string(event, "hook_event_name");
    if (sessionId == null || name == null) {
      throw new IOException("hook input without session_id or hook_event_name");
    }
    String session = fileName(sessionId);
    Path state = capture.resolve("state").resolve(session);
    switch (name) {
      case "SessionStart" -> {
        // resume and compaction start the same session again: keep the first baseline
        Path file = state.resolve(SESSION_STATE);
        if (!Files.exists(file)) {
          save(file, snapshot(event, state).toJson());
        }
      }
      case "SessionEnd" -> sessionEnd(sessionId, session, state);
      case "PreToolUse" -> {
        if (isBash(event)) {
          Map<String, Object> json = snapshot(event, state).toJson();
          json.put("preMs", millisSince(start));
          save(state.resolve(callKey(event)), json);
        }
      }
      case "PostToolUse", "PostToolUseFailure" -> {
        if (isBash(event)) {
          postToolUse(event, sessionId, session, state, start);
        }
      }
      default -> {
        // not an event to capture
      }
    }
  }

  private void postToolUse(
      Map<?, ?> event, String sessionId, String session, Path state, long start)
      throws IOException {
    Path file = state.resolve(callKey(event));
    if (!Files.exists(file)) {
      return;
    }
    Map<?, ?> json = Json.parseObject(Files.readString(file));
    Files.delete(file);
    Snapshot before = Snapshot.fromJson(json);
    Snapshot.Filter filter = filter();
    Snapshot after = before.retake(filter, state);
    SortedMap<String, String> changes = before.changesTo(after, filter, state);

    Map<String, Object> common = new LinkedHashMap<>();
    common.put("sessionId", sessionId);
    common.put("toolUseId", string(event, "tool_use_id"));
    common.put("cmd", command(event));
    String ts = Instant.now().toString();
    List<String> lines = changeLines("change", common, before.root(), changes, ts);
    Map<String, Object> timing = new LinkedHashMap<>();
    timing.put("kind", "timing");
    timing.putAll(common);
    timing.put("preMs", json.get("preMs"));
    timing.put("postMs", millisSince(start));
    timing.put("changes", changes.size());
    timing.put("truncated", before.truncated() || after.truncated());
    timing.put("ts", ts);
    lines.add(Json.write(timing));
    append(session, lines);
  }

  private void sessionEnd(String sessionId, String session, Path state) throws IOException {
    Path file = state.resolve(SESSION_STATE);
    if (Files.exists(file)) {
      Snapshot before = Snapshot.fromJson(Json.parseObject(Files.readString(file)));
      Snapshot.Filter filter = filter();
      Snapshot after = before.retake(filter, state);
      Map<String, Object> common = new LinkedHashMap<>();
      common.put("sessionId", sessionId);
      common.put("startHead", before.head());
      common.put("endHead", after.head());
      append(
          session,
          changeLines(
              "session-change",
              common,
              before.root(),
              before.changesTo(after, filter, state),
              Instant.now().toString()));
    }
    // also drops the snapshots of calls that never finished (denied, interrupted)
    if (Files.isDirectory(state)) {
      List<Path> left;
      try (Stream<Path> files = Files.list(state)) {
        left = files.toList();
      }
      for (Path path : left) {
        Files.delete(path);
      }
      Files.delete(state);
    }
  }

  private static List<String> changeLines(
      String kind,
      Map<String, Object> common,
      Path root,
      SortedMap<String, String> changes,
      String ts)
      throws IOException {
    List<String> lines = new ArrayList<>();
    for (Map.Entry<String, String> change : changes.entrySet()) {
      Map<String, Object> line = new LinkedHashMap<>();
      line.put("kind", kind);
      line.putAll(common);
      line.put("path", root.resolve(change.getKey()).toString());
      line.put("relPath", change.getKey());
      line.put("op", change.getValue());
      line.put("ts", ts);
      lines.add(Json.write(line));
    }
    return lines;
  }

  private void append(String session, List<String> lines) throws IOException {
    if (!lines.isEmpty()) {
      // one write, so that parallel hooks do not interleave their lines
      Files.writeString(
          capture.resolve(session + ".jsonl"),
          String.join("\n", lines) + "\n",
          StandardOpenOption.CREATE,
          StandardOpenOption.APPEND);
    }
  }

  private Snapshot snapshot(Map<?, ?> event, Path state) throws IOException {
    String cwd = string(event, "cwd");
    if (cwd == null) {
      throw new IOException("hook input without cwd");
    }
    Files.createDirectories(state);
    return Snapshot.take(Path.of(cwd), filter(), state);
  }

  private Snapshot.Filter filter() throws IOException {
    Path file = capture.resolve("exclude");
    List<PathMatcher> excludes = new ArrayList<>();
    if (Files.exists(file)) {
      for (String line : Files.readAllLines(file)) {
        String glob = line.strip();
        if (!glob.isEmpty() && !glob.startsWith("#")) {
          excludes.add(FileSystems.getDefault().getPathMatcher("glob:" + glob));
        }
      }
    }
    return new Snapshot.Filter(excludes, home);
  }

  private static void save(Path file, Map<String, Object> json) throws IOException {
    Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
    Files.writeString(tmp, Json.write(json));
    Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
  }

  private static boolean isBash(Map<?, ?> event) {
    return "Bash".equals(event.get("tool_name"));
  }

  private static String command(Map<?, ?> event) {
    return event.get("tool_input") instanceof Map<?, ?> input ? string(input, "command") : null;
  }

  /** The snapshot file of a call: by tool_use_id, else by a hash of the command. */
  private static String callKey(Map<?, ?> event) {
    String id = string(event, "tool_use_id");
    if (id != null) {
      return "call-" + fileName(id) + ".json";
    }
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256")
              .digest(String.valueOf(command(event)).getBytes(StandardCharsets.UTF_8));
      return "cmd-" + HexFormat.of().formatHex(hash) + ".json";
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** An identifier from the input, made safe to use as a file name. */
  private static String fileName(String id) {
    String safe = id.replaceAll("[^A-Za-z0-9_-]", "_");
    return safe.length() > 100 ? safe.substring(0, 100) : safe;
  }

  private static String string(Map<?, ?> map, String key) {
    return map.get(key) instanceof String s && !s.isEmpty() ? s : null;
  }

  private static long millisSince(long startNanos) {
    return (System.nanoTime() - startNanos) / 1_000_000;
  }

  private void log(Exception error) throws IOException {
    StringWriter trace = new StringWriter();
    error.printStackTrace(new PrintWriter(trace));
    Files.writeString(
        capture.resolve("hook.log"),
        Instant.now() + " " + trace,
        StandardOpenOption.CREATE,
        StandardOpenOption.APPEND);
  }
}
