package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * E11: one {@link PlanRow} per {@code ExitPlanMode} call, in call order.
 *
 * <p>The plan text is the call's {@code plan} input. {@code accepted} is true when the call got an
 * OK result; a rejected, interrupted, errored or unanswered call is not accepted.
 *
 * <p>The {@code planFile} column matches the call against the {@link PlanFile}s of the extract
 * context: candidates whose content equals the plan text exactly are preferred, then those equal
 * after whitespace normalization; among the candidates the file whose mtime is nearest the call
 * wins, ties going to the smaller path.
 *
 * <p>A call without plan text is matched through the transcript instead: the file named by its
 * {@code planFilePath} input, or else the plan file that the same agent last wrote or edited before
 * the call. Only a file that the context holds is matched.
 */
public final class PlanExtractor implements Extractor<PlanRow> {

  public static final String ID = "E11";

  /** The tool that submits a plan for approval. */
  static final String TOOL_NAME = "ExitPlanMode";

  private static final Set<String> WRITE_TOOLS = Set.of("Write", "Edit", "MultiEdit");

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<PlanRow> rowType() {
    return PlanRow.class;
  }

  @Override
  public Stream<PlanRow> extract(Session s, ExtractContext ctx) {
    List<PlanFile> files = ctx.planFiles();
    List<PlanRow> rows = new ArrayList<>();
    // The plan file each agent (null: the main agent) wrote or edited last.
    Map<String, String> written = new HashMap<>();
    for (ToolCall c : ToolCalls.pair(s)) {
      if (TOOL_NAME.equals(c.name()) && c.entryUuid() != null) {
        rows.add(row(s, c, files, written.get(c.agentId())));
      } else if (c.status() == ToolCall.Status.OK
          && c.name() != null
          && WRITE_TOOLS.contains(c.name())) {
        String file = findByPath(text(c.input(), "file_path"), files);
        if (file != null) {
          written.put(c.agentId(), file);
        }
      }
    }
    return rows.stream();
  }

  private static PlanRow row(Session s, ToolCall c, List<PlanFile> files, String lastWritten) {
    String plan = planText(c.input());
    String file;
    if (plan != null) {
      file = matchPlanFile(plan, c.timestamp(), files);
    } else {
      String named = text(c.input(), "planFilePath");
      file = named != null ? findByPath(named, files) : lastWritten;
    }
    return new PlanRow(
        s.id(),
        c.agentId(),
        c.entryUuid(),
        c.toolUseId(),
        c.timestamp(),
        plan,
        c.status() == ToolCall.Status.OK,
        file);
  }

  /** The {@code plan} input as text, or null when absent or blank. */
  static String planText(JsonNode input) {
    return text(input, "plan");
  }

  /** A string input of a call, or null when absent or blank. */
  private static String text(JsonNode input, String field) {
    if (input == null) {
      return null;
    }
    JsonNode value = input.get(field);
    if (value == null || !value.isTextual() || value.asText().isBlank()) {
      return null;
    }
    return value.asText();
  }

  /**
   * The path of the plan file that a tool path names, or null. The tool path is the file's own
   * path, or ends with {@code .claude/plans/<name>} (a transcript read from another machine or a
   * copied config dir).
   */
  private static String findByPath(String toolPath, List<PlanFile> files) {
    if (toolPath == null) {
      return null;
    }
    String wanted = toolPath.replace('\\', '/');
    for (PlanFile f : files) {
      String path = f.path().replace('\\', '/');
      String name = path.substring(path.lastIndexOf('/') + 1);
      if (wanted.equals(path) || wanted.endsWith("/.claude/plans/" + name)) {
        return f.path();
      }
    }
    return null;
  }

  /** The path of the plan file that matches the plan text, or null. */
  static String matchPlanFile(String planText, Instant ts, List<PlanFile> files) {
    if (planText == null || files.isEmpty()) {
      return null;
    }
    List<PlanFile> candidates = files.stream().filter(f -> planText.equals(f.content())).toList();
    if (candidates.isEmpty()) {
      String wanted = normalize(planText);
      candidates = files.stream().filter(f -> wanted.equals(normalize(f.content()))).toList();
    }
    if (candidates.isEmpty()) {
      return null;
    }
    Comparator<PlanFile> byDistance =
        Comparator.comparingLong((PlanFile f) -> distanceMillis(f.mtime(), ts))
            .thenComparing(PlanFile::path);
    return candidates.stream().min(byDistance).map(PlanFile::path).orElse(null);
  }

  private static long distanceMillis(Instant mtime, Instant ts) {
    if (mtime == null || ts == null) {
      return Long.MAX_VALUE;
    }
    return Math.abs(mtime.toEpochMilli() - ts.toEpochMilli());
  }

  /** Text with every run of whitespace collapsed to one space and the ends removed. */
  static String normalize(String text) {
    return text == null ? "" : text.replaceAll("\\s+", " ").strip();
  }
}
