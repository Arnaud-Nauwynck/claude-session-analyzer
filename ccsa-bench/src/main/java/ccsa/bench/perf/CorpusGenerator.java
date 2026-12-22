package ccsa.bench.perf;

import ccsa.fixtures.Corpus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Builds a synthetic Claude config directory ({@code projects/...}) for the performance benchmarks.
 *
 * <p>Sessions are clones of the redacted corpus sessions with new session, entry, message, tool use
 * and agent ids, shifted timestamps and a different working directory. The corpus has too few tool
 * calls for its size (about one per 27 KB), so every clone is extended with synthetic tool calls
 * (varied tools, paths, commands and outcomes) until the requested density is reached.
 *
 * <p>The output depends only on the corpus and the {@link Spec}: no clock, no unseeded randomness.
 */
public final class CorpusGenerator {

  /** Name of the file that records what a generated directory holds. */
  public static final String MANIFEST = "perf-corpus.json";

  /** Version of the generation algorithm; a change invalidates previously generated corpora. */
  private static final int VERSION = 1;

  /** Smallest accepted bytes per requested tool call: a synthetic call takes about 1.3 KB. */
  static final long MIN_BYTES_PER_CALL = 2048;

  private static final int PROJECTS = 40;
  private static final Instant END = Instant.parse("2026-12-01T00:00:00Z");
  private static final int SPREAD_SECONDS = 180 * 24 * 3600;
  private static final ObjectMapper JSON = new ObjectMapper();

  private static final Set<String> ID_KEYS =
      Set.of(
          "uuid",
          "parentUuid",
          "logicalParentUuid",
          "leafUuid",
          "messageId",
          "sessionId",
          "tool_use_id",
          "toolUseID",
          "toolUseId",
          "parentToolUseID",
          "sourceToolUseID",
          "sourceToolAssistantUUID",
          "requestId",
          "promptId",
          "agentId");

  private static final List<String> DIRS =
      List.of("src/main/java/app", "src/test/java/app", "web/src", "docs", "scripts", "config");
  private static final List<String> STEMS =
      List.of("Order", "User", "Parser", "Index", "Cache", "Router", "Report", "Billing", "Auth");
  private static final List<String> EXTS = List.of("java", "ts", "md", "sh", "yml", "json", "py");
  private static final List<String> COMMANDS =
      List.of(
          "git status",
          "git diff --stat",
          "git log --oneline -20",
          "mvn -q test",
          "npm run build",
          "npm test -- --watch=false",
          "ls -la",
          "grep -rn TODO src",
          "find . -name '*.java'",
          "cat pom.xml",
          "docker ps",
          "pytest -q",
          "cargo check",
          "make lint",
          "curl -s localhost:8080/health");

  private CorpusGenerator() {}

  /**
   * @param targetBytes total size of the generated JSONL files; generation stops once reached
   * @param targetToolCalls least number of tool calls
   * @param seed the random seed
   */
  public record Spec(long targetBytes, long targetToolCalls, long seed) {
    public Spec {
      if (targetBytes <= 0 || targetToolCalls < 0) {
        throw new IllegalArgumentException("size must be positive, tool calls not negative");
      }
      if (targetToolCalls > 0 && targetBytes / targetToolCalls < MIN_BYTES_PER_CALL) {
        throw new IllegalArgumentException(
            "need at least " + MIN_BYTES_PER_CALL + " bytes per tool call");
      }
    }
  }

  /** What was generated. */
  public record Summary(long bytes, long toolCalls, int sessions, int files) {}

  private record Template(String sessionId, String cwd, Instant start, List<Source> files) {}

  /** One file of a template; {@code agentId} is null for the main file. */
  private record Source(String agentId, List<ObjectNode> entries, long toolCalls) {}

  /**
   * Generates the corpus under {@code configDir}. A directory that already holds the corpus of the
   * same spec is kept as it is; one holding another generated corpus is replaced; any other
   * non-empty directory is refused.
   */
  public static Summary generate(Path configDir, Spec spec) throws IOException {
    Path manifest = configDir.resolve(MANIFEST);
    if (Files.isRegularFile(manifest)) {
      JsonNode m = JSON.readTree(manifest.toFile());
      if (m.path("version").asInt() == VERSION
          && m.path("targetBytes").asLong() == spec.targetBytes()
          && m.path("targetToolCalls").asLong() == spec.targetToolCalls()
          && m.path("seed").asLong() == spec.seed()) {
        return new Summary(
            m.path("bytes").asLong(),
            m.path("toolCalls").asLong(),
            m.path("sessions").asInt(),
            m.path("files").asInt());
      }
      // The manifest marks the directory as ours, so it may be replaced.
      Files.delete(manifest);
      Dirs.delete(configDir.resolve("projects"));
    } else if (Files.isDirectory(configDir.resolve("projects"))) {
      // Left by an interrupted run (marker present) or not ours.
      if (!Files.exists(configDir.resolve(MANIFEST + ".partial"))) {
        throw new IOException(configDir + " holds projects/ that this generator did not write");
      }
      Dirs.delete(configDir.resolve("projects"));
    }
    Files.createDirectories(configDir);
    Path partial = configDir.resolve(MANIFEST + ".partial");
    Files.writeString(partial, "");
    Summary s = write(configDir, spec, templates());
    ObjectNode m = JSON.createObjectNode();
    m.put("version", VERSION);
    m.put("targetBytes", spec.targetBytes());
    m.put("targetToolCalls", spec.targetToolCalls());
    m.put("seed", spec.seed());
    m.put("bytes", s.bytes());
    m.put("toolCalls", s.toolCalls());
    m.put("sessions", s.sessions());
    m.put("files", s.files());
    JSON.writeValue(manifest.toFile(), m);
    Files.delete(partial);
    return s;
  }

  private static Summary write(Path configDir, Spec spec, List<Template> templates)
      throws IOException {
    Random pick = new Random(spec.seed());
    double callsPerByte = (double) spec.targetToolCalls() / spec.targetBytes();
    Output out = new Output();
    int sessions = 0;
    while (out.bytes < spec.targetBytes()) {
      Template t = templates.get(pick.nextInt(templates.size()));
      new Clone(spec.seed(), sessions, t).write(configDir, out, callsPerByte);
      sessions++;
    }
    return new Summary(out.bytes, out.toolCalls, sessions, out.files);
  }

  /** Running totals. */
  private static final class Output {
    long bytes;
    long toolCalls;
    int files;

    void line(OutputStream os, JsonNode entry) throws IOException {
      byte[] b = JSON.writeValueAsBytes(entry);
      os.write(b);
      os.write('\n');
      bytes += b.length + 1L;
    }
  }

  /** One session being written from a template. */
  private static final class Clone {
    private final Random random;
    private final String salt;
    private final Template template;
    private final String cwd;
    private final long shiftMillis;
    private final String sessionId;
    private Instant last;
    private String parentUuid;
    private String version = "2.1.354";

    Clone(long seed, int index, Template template) {
      this.random = new Random(seed * 1_000_003L + index);
      this.salt = seed + ":" + index + ":";
      this.template = template;
      this.cwd = "/home/bench/work/proj-" + random.nextInt(PROJECTS);
      Instant start = END.minusSeconds(random.nextInt(SPREAD_SECONDS));
      this.shiftMillis = ChronoUnit.MILLIS.between(template.start(), start);
      this.sessionId = mapId("sessionId", template.sessionId());
      this.last = start;
    }

    void write(Path configDir, Output out, double callsPerByte) throws IOException {
      Path project = configDir.resolve("projects").resolve(cwd.replaceAll("[^A-Za-z0-9]", "-"));
      Files.createDirectories(project);
      for (Source source : template.files()) {
        boolean main = source.agentId() == null;
        Path file =
            main
                ? project.resolve(sessionId + ".jsonl")
                : project
                    .resolve(sessionId)
                    .resolve("subagents")
                    .resolve("agent-" + mapId("agentId", source.agentId()) + ".jsonl");
        Files.createDirectories(file.getParent());
        try (OutputStream os =
            new java.io.BufferedOutputStream(Files.newOutputStream(file), 1 << 16)) {
          for (ObjectNode entry : source.entries()) {
            ObjectNode copy = entry.deepCopy();
            rewrite(copy);
            if (main && copy.path("uuid").isTextual()) {
              parentUuid = copy.path("uuid").asText();
              version = copy.path("version").asText(version);
            }
            out.line(os, copy);
          }
          out.toolCalls += source.toolCalls();
          // The main file is written last, so it tops up the density for the whole session.
          if (main) {
            while (out.toolCalls < Math.ceil(out.bytes * callsPerByte)) {
              syntheticCall(os, out);
            }
          }
        }
        out.files++;
      }
    }

    private String mapId(String key, String old) {
      byte[] seeded = (salt + old).getBytes(StandardCharsets.UTF_8);
      String uuid = UUID.nameUUIDFromBytes(seeded).toString();
      if (key.equals("agentId")) {
        return uuid.replace("-", "").substring(0, 16);
      }
      for (String prefix : List.of("toolu_", "msg_", "req_")) {
        if (old.startsWith(prefix)) {
          return prefix + uuid.replace("-", "").substring(0, 24);
        }
      }
      return uuid;
    }

    private void rewrite(JsonNode node) {
      if (node instanceof ObjectNode o) {
        for (Map.Entry<String, JsonNode> e : o.properties()) {
          String key = e.getKey();
          JsonNode v = e.getValue();
          if (!v.isTextual()) {
            rewrite(v);
            continue;
          }
          String s = v.asText();
          if (ID_KEYS.contains(key)
              || (key.equals("id") && (s.startsWith("toolu_") || s.startsWith("msg_")))) {
            e.setValue(o.textNode(mapId(key, s)));
          } else if (key.equals("timestamp")) {
            e.setValue(o.textNode(shift(s)));
          } else if (template.cwd() != null && s.contains(template.cwd())) {
            e.setValue(o.textNode(s.replace(template.cwd(), cwd)));
          }
        }
      } else if (node instanceof ArrayNode a) {
        for (JsonNode child : a) {
          rewrite(child);
        }
      }
    }

    private String shift(String timestamp) {
      try {
        Instant t = Instant.parse(timestamp).plusMillis(shiftMillis);
        if (t.isAfter(last)) {
          last = t;
        }
        return t.toString();
      } catch (DateTimeParseException e) {
        return timestamp;
      }
    }

    /** Appends an assistant entry with one tool use, then the user entry with its result. */
    private void syntheticCall(OutputStream os, Output out) throws IOException {
      String n = "synthetic-" + out.toolCalls;
      String toolUseId = mapId("tool_use_id", "toolu_" + n);
      String file =
          cwd
              + "/"
              + any(DIRS)
              + "/"
              + any(STEMS)
              + random.nextInt(40)
              + "."
              + any(EXTS);
      boolean error = random.nextInt(20) == 0;

      ObjectNode input = JSON.createObjectNode();
      String tool;
      int kind = random.nextInt(100);
      if (kind < 40) {
        tool = "Bash";
        String command = any(COMMANDS);
        input.put("command", random.nextBoolean() ? command : command + " " + file);
        input.put("description", "Run " + command);
      } else if (kind < 65) {
        tool = "Read";
        input.put("file_path", file);
      } else if (kind < 78) {
        tool = "Edit";
        input.put("file_path", file);
        input.put("old_string", "return " + random.nextInt(1000) + ";");
        input.put("new_string", "return " + random.nextInt(1000) + ";");
      } else if (kind < 84) {
        tool = "Write";
        input.put("file_path", file);
        input.put("content", filler(200));
      } else if (kind < 92) {
        tool = "Grep";
        input.put("pattern", any(STEMS));
        input.put("path", cwd + "/" + any(DIRS));
      } else if (kind < 97) {
        tool = "Glob";
        input.put("pattern", "**/*." + any(EXTS));
      } else {
        tool = "mcp__tracker__search";
        input.put("query", any(STEMS));
      }

      ObjectNode call = envelope("assistant", mapId("uuid", n + "-a"));
      ObjectNode message = call.putObject("message");
      message.put("id", mapId("id", "msg_" + n));
      message.put("type", "message");
      message.put("role", "assistant");
      message.put("model", random.nextInt(4) == 0 ? "claude-haiku-5-5" : "claude-sonnet-5-6");
      ObjectNode use = message.putArray("content").addObject();
      use.put("type", "tool_use");
      use.put("id", toolUseId);
      use.put("name", tool);
      use.set("input", input);
      ObjectNode usage = message.putObject("usage");
      usage.put("input_tokens", 100 + random.nextInt(5000));
      usage.put("output_tokens", 20 + random.nextInt(800));
      out.line(os, call);

      ObjectNode reply = envelope("user", mapId("uuid", n + "-r"));
      ObjectNode replyMessage = reply.putObject("message");
      replyMessage.put("role", "user");
      ObjectNode result = replyMessage.putArray("content").addObject();
      result.put("type", "tool_result");
      result.put("tool_use_id", toolUseId);
      result.put(
          "content",
          error ? "Exit code 1\nerror: " + filler(80) : filler(40 + random.nextInt(400)));
      if (error) {
        result.put("is_error", true);
      }
      out.line(os, reply);
      out.toolCalls++;
    }

    private ObjectNode envelope(String type, String uuid) {
      last = last.plusMillis(50 + random.nextInt(20_000));
      ObjectNode e = JSON.createObjectNode();
      e.put("parentUuid", parentUuid);
      e.put("isSidechain", false);
      e.put("userType", "external");
      e.put("cwd", cwd);
      e.put("sessionId", sessionId);
      e.put("version", version);
      e.put("gitBranch", "main");
      e.put("type", type);
      e.put("uuid", uuid);
      e.put("timestamp", last.toString());
      parentUuid = uuid;
      return e;
    }

    private String any(List<String> values) {
      return values.get(random.nextInt(values.size()));
    }

    private String filler(int length) {
      StringBuilder b = new StringBuilder(length + 16);
      while (b.length() < length) {
        b.append(any(STEMS)).append(' ').append(random.nextInt(100_000)).append('\n');
      }
      return b.substring(0, length);
    }
  }

  /** Every corpus session, in a stable order. */
  private static List<Template> templates() throws IOException {
    List<Template> out = new ArrayList<>();
    for (String fixture : Corpus.fixtures()) {
      Path projects = Corpus.path(fixture).resolve("claude").resolve("projects");
      if (!Files.isDirectory(projects)) {
        continue;
      }
      for (Path project : sorted(projects)) {
        for (Path main : sorted(project)) {
          if (main.getFileName().toString().endsWith(".jsonl")) {
            Template t = template(main);
            if (t != null) {
              out.add(t);
            }
          }
        }
      }
    }
    if (out.isEmpty()) {
      throw new IOException("no session in the corpus");
    }
    return out;
  }

  private static Template template(Path main) throws IOException {
    String name = main.getFileName().toString();
    String sessionId = name.substring(0, name.length() - ".jsonl".length());
    List<Source> files = new ArrayList<>();
    Path subagents = main.resolveSibling(sessionId).resolve("subagents");
    if (Files.isDirectory(subagents)) {
      for (Path sub : sorted(subagents)) {
        String n = sub.getFileName().toString();
        if (n.startsWith("agent-") && n.endsWith(".jsonl")) {
          files.add(source(sub, n.substring("agent-".length(), n.length() - ".jsonl".length())));
        }
      }
    }
    Source mainSource = source(main, null);
    files.add(mainSource);
    String cwd = null;
    Instant start = null;
    for (ObjectNode e : mainSource.entries()) {
      if (cwd == null && e.path("cwd").isTextual()) {
        cwd = e.path("cwd").asText();
      }
      if (start == null && e.path("timestamp").isTextual()) {
        start = Instant.parse(e.path("timestamp").asText());
      }
    }
    return start == null ? null : new Template(sessionId, cwd, start, files);
  }

  /** The JSON object lines of a file; broken lines of the corpus are left out. */
  private static Source source(Path file, String agentId) throws IOException {
    List<ObjectNode> entries = new ArrayList<>();
    long toolCalls = 0;
    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      try {
        if (JSON.readTree(line) instanceof ObjectNode o) {
          entries.add(o);
          for (JsonNode block : o.path("message").path("content")) {
            if (block.path("type").asText().equals("tool_use")) {
              toolCalls++;
            }
          }
        }
      } catch (JsonProcessingException e) {
        // A deliberately truncated fixture line.
      }
    }
    return new Source(agentId, entries, toolCalls);
  }

  private static List<Path> sorted(Path dir) throws IOException {
    try (Stream<Path> s = Files.list(dir)) {
      return s.sorted((a, b) -> a.toString().compareTo(b.toString())).toList();
    }
  }

  /** SHA-256 over the relative names and contents of all files, to compare two generations. */
  static String digest(Path dir) throws IOException {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      try (Stream<Path> walk = Files.walk(dir)) {
        walk.filter(Files::isRegularFile)
            .sorted()
            .forEach(
                p -> {
                  try {
                    md.update(dir.relativize(p).toString().getBytes(StandardCharsets.UTF_8));
                    md.update(Files.readAllBytes(p));
                  } catch (IOException e) {
                    throw new UncheckedIOException(e);
                  }
                });
      }
      return HexFormat.of().formatHex(md.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
