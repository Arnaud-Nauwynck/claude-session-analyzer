package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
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
 * wins, ties going to the smaller path. A call without plan text matches nothing.
 */
public final class PlanExtractor implements Extractor<PlanRow> {

  public static final String ID = "E11";

  /** The tool that submits a plan for approval. */
  static final String TOOL_NAME = "ExitPlanMode";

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
    return ToolCalls.pair(s).stream()
        .filter(c -> TOOL_NAME.equals(c.name()) && c.entryUuid() != null)
        .map(c -> row(s, c, files))
        .toList()
        .stream();
  }

  private static PlanRow row(Session s, ToolCall c, List<PlanFile> files) {
    String plan = planText(c.input());
    return new PlanRow(
        s.id(),
        c.agentId(),
        c.entryUuid(),
        c.toolUseId(),
        c.timestamp(),
        plan,
        c.status() == ToolCall.Status.OK,
        matchPlanFile(plan, c.timestamp(), files));
  }

  /** The {@code plan} input as text, or null when absent or blank. */
  static String planText(JsonNode input) {
    if (input == null) {
      return null;
    }
    JsonNode plan = input.get("plan");
    if (plan == null || !plan.isTextual() || plan.asText().isBlank()) {
      return null;
    }
    return plan.asText();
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
