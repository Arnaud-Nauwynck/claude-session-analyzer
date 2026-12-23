package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.NormalizedPath;
import ccsa.core.model.AssistantEntry;
import ccsa.core.model.Entry;
import ccsa.core.model.SourcePos;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SessionEntry;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * E03: one {@link ToolCallRow} per tool call of the session, in the order of {@link
 * ToolCalls#pair}. Subagent calls are included and tagged with their agent id. Token-free and
 * deterministic: nothing depends on the wall clock or on the machine's paths, so the result file is
 * recorded by its name only.
 */
public final class ToolCallExtractor implements Extractor<ToolCallRow> {

  public static final String ID = "E03";

  /** Tool name of an orphan result, whose tool use is missing. */
  static final String UNKNOWN_TOOL = "(unknown)";

  /** Maximum length of an input digest and of a Bash command in a digest. */
  static final int DIGEST_MAX = 200;

  /** Maximum length of the head of an error result. */
  static final int ERROR_HEAD_MAX = 512;

  /** The prefix Claude Code writes when it replaces a large tool output by a file reference. */
  static final String PERSISTED_OUTPUT = "<persisted-output>";

  private static final Map<String, String> LANGUAGE_BY_EXTENSION =
      Map.ofEntries(
          Map.entry("java", "java"),
          Map.entry("kt", "kotlin"),
          Map.entry("groovy", "groovy"),
          Map.entry("gradle", "groovy"),
          Map.entry("py", "python"),
          Map.entry("js", "javascript"),
          Map.entry("mjs", "javascript"),
          Map.entry("cjs", "javascript"),
          Map.entry("jsx", "jsx"),
          Map.entry("ts", "typescript"),
          Map.entry("tsx", "tsx"),
          Map.entry("go", "go"),
          Map.entry("rs", "rust"),
          Map.entry("c", "c"),
          Map.entry("h", "c"),
          Map.entry("cpp", "cpp"),
          Map.entry("cc", "cpp"),
          Map.entry("hpp", "cpp"),
          Map.entry("md", "markdown"),
          Map.entry("json", "json"),
          Map.entry("yml", "yaml"),
          Map.entry("yaml", "yaml"),
          Map.entry("toml", "toml"),
          Map.entry("xml", "xml"),
          Map.entry("html", "html"),
          Map.entry("css", "css"),
          Map.entry("sql", "sql"),
          Map.entry("sh", "shell"),
          Map.entry("bash", "shell"));

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<ToolCallRow> rowType() {
    return ToolCallRow.class;
  }

  @Override
  public Stream<ToolCallRow> extract(Session s, ExtractContext ctx) {
    Map<String, String> promptByEntry = promptsByEntry(s);
    return ToolCalls.pair(s).stream().map(c -> row(s, c, promptByEntry, ctx));
  }

  /** For each assistant entry uuid: the uuid of the last prompt of its agent before it. */
  static Map<String, String> promptsByEntry(Session s) {
    Map<String, String> out = new HashMap<>();
    Map<String, String> lastPrompt = new HashMap<>();
    for (SessionEntry se : s.entries()) {
      String agentKey = se.agentId() == null ? "" : se.agentId();
      Entry e = se.entry();
      if (SessionAssembler.isPrompt(e)) {
        lastPrompt.put(agentKey, e.uuid());
      } else if (e instanceof AssistantEntry && e.uuid() != null) {
        String p = lastPrompt.get(agentKey);
        if (p != null) {
          out.put(e.uuid(), p);
        }
      }
    }
    return out;
  }

  private static ToolCallRow row(
      Session s, ToolCall c, Map<String, String> promptByEntry, ExtractContext ctx) {
    boolean orphan = c.name() == null;
    String tool = orphan ? UNKNOWN_TOOL : c.name();
    ToolResultBlock r = c.result();
    String text = r == null ? "" : payloadText(r.content());
    boolean isError = r != null && r.isError();

    FilePath fp = filePath(s, c, ctx);
    return new ToolCallRow(
        c.toolUseId(),
        s.id(),
        c.agentId(),
        c.entryUuid(),
        orphan ? null : promptByEntry.get(c.entryUuid()),
        c.assistantMessageId(),
        tool,
        orphan ? null : digest(tool, c.input()),
        c.input(),
        c.status(),
        isError,
        text.getBytes(StandardCharsets.UTF_8).length,
        isError ? head(text) : null,
        c.latency() == null ? null : c.latency().toMillis(),
        c.timestamp(),
        contentFormat(tool, c.input()),
        text.startsWith(PERSISTED_OUTPUT),
        resultFile(c.resultPos()),
        c.resultPos() == null ? -1 : c.resultPos().byteOffset(),
        c.resultPos() == null ? -1 : c.resultPos().byteLength(),
        fp.absolute(),
        fp.repoRelative());
  }

  /** A file path of a file tool, absolute and repo-relative; both null when there is none. */
  private record FilePath(String absolute, String repoRelative) {
    static final FilePath NONE = new FilePath(null, null);
  }

  private static FilePath filePath(Session s, ToolCall c, ExtractContext ctx) {
    if (c.input() == null || c.name() == null || s.cwd() == null || !isFileTool(c.name())) {
      return FilePath.NONE;
    }
    String raw = text(c.input(), "file_path");
    if (raw == null) {
      raw = text(c.input(), "notebook_path");
    }
    if (raw == null || raw.isBlank()) {
      return FilePath.NONE;
    }
    NormalizedPath np = ctx.normalizePath(raw, c.cwdOr(s.cwd()), null, s.cwd());
    return new FilePath(np.absolute(), np.repoRelative());
  }

  private static boolean isFileTool(String tool) {
    return switch (tool) {
      case "Read", "Edit", "MultiEdit", "Write", "NotebookEdit", "NotebookRead" -> true;
      default -> false;
    };
  }

  /**
   * The summary of a tool input: the command for Bash, the file for file tools, pattern and path
   * for Grep, pattern for Glob, subagent type and description for Agent and Task, the first string
   * argument for MCP tools, else the JSON of the input. Cut to {@value #DIGEST_MAX} characters.
   */
  static String digest(String tool, JsonNode in) {
    if (in == null) {
      return null;
    }
    String out =
        switch (tool) {
          case "Bash" -> text(in, "command");
          case "Read", "Edit", "MultiEdit", "Write", "NotebookEdit", "NotebookRead" ->
              firstNonNull(text(in, "file_path"), text(in, "notebook_path"));
          case "Grep" -> joined(text(in, "pattern"), text(in, "path"), " in ");
          case "Glob" -> text(in, "pattern");
          case "Agent", "Task" -> joined(text(in, "subagent_type"), text(in, "description"), ": ");
          default -> tool.startsWith("mcp__") ? firstString(in) : in.toString();
        };
    if (out == null) {
      out = in.toString();
    }
    return cut(out, DIGEST_MAX);
  }

  /** The language or format of the tool's content; see {@link ToolCallRow#contentFormat()}. */
  static String contentFormat(String tool, JsonNode in) {
    return switch (tool) {
      case "Bash" -> "shell";
      case "Grep" -> "grep-prefix";
      case "Read", "Edit", "MultiEdit", "Write", "NotebookEdit", "NotebookRead" ->
          languageOf(firstNonNull(text(in, "file_path"), text(in, "notebook_path")));
      default -> "json";
    };
  }

  /** The language of a file, from its extension; {@code text} when unknown. */
  static String languageOf(String path) {
    if (path == null) {
      return "text";
    }
    int slash = path.lastIndexOf('/');
    int dot = path.lastIndexOf('.');
    if (dot < 0 || dot < slash) {
      return "text";
    }
    String ext = path.substring(dot + 1).toLowerCase(Locale.ROOT);
    return LANGUAGE_BY_EXTENSION.getOrDefault(ext, "text");
  }

  /** The file name of the JSONL file of a source position, or null. */
  private static String resultFile(SourcePos pos) {
    if (pos == null || pos.file() == null) {
      return null;
    }
    Path name = pos.file().getFileName();
    return name == null ? null : name.toString();
  }

  /** The text of a result payload: a string, or the concatenated text blocks of an array. */
  static String payloadText(JsonNode content) {
    if (content == null) {
      return "";
    }
    if (content.isTextual()) {
      return content.asText();
    }
    if (content.isArray()) {
      StringBuilder sb = new StringBuilder();
      for (JsonNode element : content) {
        JsonNode t = element.get("text");
        if (t != null && t.isTextual()) {
          sb.append(t.asText());
        }
      }
      return sb.toString();
    }
    return "";
  }

  private static String head(String text) {
    return cut(text, ERROR_HEAD_MAX);
  }

  /** At most {@code max} code points of {@code text}. */
  static String cut(String text, int max) {
    if (text.codePointCount(0, text.length()) <= max) {
      return text;
    }
    return text.substring(0, text.offsetByCodePoints(0, max));
  }

  private static String text(JsonNode in, String field) {
    if (in == null) {
      return null;
    }
    JsonNode v = in.get(field);
    return v != null && v.isTextual() ? v.asText() : null;
  }

  private static String firstString(JsonNode in) {
    for (JsonNode v : in) {
      if (v.isTextual()) {
        return v.asText();
      }
    }
    return null;
  }

  private static String firstNonNull(String a, String b) {
    return a != null ? a : b;
  }

  /** {@code a sep b}, or whichever of them is present, or null when neither is. */
  private static String joined(String a, String b, String sep) {
    if (a == null) {
      return b;
    }
    return b == null ? a : a + sep + b;
  }
}
