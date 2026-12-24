package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.model.AssistantEntry;
import ccsa.core.model.ContentBlock;
import ccsa.core.model.Entry;
import ccsa.core.model.SystemEntry;
import ccsa.core.model.TextBlock;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.model.UserEntry;
import ccsa.core.session.Session;
import ccsa.core.session.SessionEntry;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import ccsa.core.text.Texts;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * E07: one {@link ErrorEventRow} per error or interruption. The rows follow the session's entries
 * in order; orphan tool uses come last, in the order of their tool use. Rows without an entry uuid
 * are left out, since every row needs one.
 *
 * <p>Corpus shapes, verified on the fixtures: an {@code is_error} tool result; a user text block
 * {@code [Request interrupted by user ...]}; an assistant entry with {@code isApiErrorMessage} and
 * text {@code API Error: ...}; a rejected result containing {@code The user doesn't want to proceed
 * with this tool use}. A system entry with an error subtype is not in the corpus; it is handled
 * from the subtype name, and covered by a synthetic fixture.
 */
public final class ErrorEventExtractor implements Extractor<ErrorEventRow> {

  public static final String ID = "E07";

  /** Maximum length of the single-lined message head. */
  static final int HEAD_MAX = 512;

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<ErrorEventRow> rowType() {
    return ErrorEventRow.class;
  }

  @Override
  public Stream<ErrorEventRow> extract(Session s, ExtractContext ctx) {
    List<ToolCall> calls = ToolCalls.pair(s);
    Map<String, String> toolById = new HashMap<>();
    for (ToolCall c : calls) {
      if (c.name() != null) {
        toolById.putIfAbsent(c.toolUseId(), c.name());
      }
    }

    List<ErrorEventRow> out = new ArrayList<>();
    for (SessionEntry se : s.entries()) {
      Entry e = se.entry();
      if (e.uuid() == null) {
        continue;
      }
      if (e instanceof UserEntry u) {
        for (ContentBlock b : u.message().content()) {
          if (b instanceof ToolResultBlock r) {
            ErrorEventRow.Kind kind = toolResultKind(r);
            if (kind != null) {
              String text = ToolCallExtractor.payloadText(r.content());
              JsonNode later = u.raw().path("toolDenialAskedLater");
              out.add(
                  row(s, se, r.toolUseId(), kind, toolById.get(r.toolUseId()), text)
                      .denialAskedLater(later.isBoolean() ? later.booleanValue() : null)
                      .refusalReason(refusalReason(u.raw().path("toolRefusal"), text))
                      .build());
            }
          } else if (b instanceof TextBlock t
              && t.text().stripLeading().startsWith(ToolCalls.INTERRUPTED_TEXT)) {
            out.add(row(s, se, null, ErrorEventRow.Kind.USER_INTERRUPT, null, t.text()).build());
          }
        }
      } else if (e instanceof AssistantEntry a && isApiError(a)) {
        out.add(apiErrorRow(s, se, a));
      } else if (e instanceof SystemEntry sys && namesAnError(sys.subtype())) {
        out.add(row(s, se, null, ErrorEventRow.Kind.API_ERROR, null, systemText(sys)).build());
      }
    }

    for (ToolCall c : calls) {
      if (c.name() != null && c.result() == null && c.status() == ToolCall.Status.ORPHAN) {
        out.add(
            ErrorEventRow.builder(s.id(), ErrorEventRow.Kind.ORPHAN_TOOL_USE)
                .agentId(c.agentId())
                .entryUuid(c.entryUuid())
                .toolUseId(c.toolUseId())
                .ts(c.timestamp())
                .tool(c.name())
                .build());
      }
    }
    return out.stream();
  }

  /** The kind of a tool result, or null when it is not an error. Rejection wins over error. */
  static ErrorEventRow.Kind toolResultKind(ToolResultBlock r) {
    String text = ToolCallExtractor.payloadText(r.content());
    if (ToolCalls.isMarked(r, text, ToolCalls.REJECTED_TEXT)) {
      return ErrorEventRow.Kind.TOOL_REJECTED;
    }
    if (ToolCalls.isMarked(r, text, ToolCalls.INTERRUPTED_TEXT)) {
      return ErrorEventRow.Kind.USER_INTERRUPT;
    }
    return r.isError() ? ErrorEventRow.Kind.TOOL_ERROR : null;
  }

  static boolean isApiError(AssistantEntry a) {
    return a.raw().path("isApiErrorMessage").asBoolean(false)
        || assistantText(a).startsWith("API Error:");
  }

  /** Whether a system entry subtype names an error, such as {@code api_error}. */
  static boolean namesAnError(String subtype) {
    return subtype != null && subtype.toLowerCase(java.util.Locale.ROOT).contains("error");
  }

  private static String assistantText(AssistantEntry a) {
    StringBuilder sb = new StringBuilder();
    for (ContentBlock b : a.message().content()) {
      if (b instanceof TextBlock t) {
        sb.append(t.text());
      }
    }
    return sb.toString();
  }

  private static String systemText(SystemEntry sys) {
    JsonNode content = sys.raw().get("content");
    if (content != null && content.isTextual()) {
      return content.asText();
    }
    return sys.subtype();
  }

  private static ErrorEventRow.Builder row(
      Session s,
      SessionEntry se,
      String toolUseId,
      ErrorEventRow.Kind kind,
      String tool,
      String text) {
    return ErrorEventRow.builder(s.id(), kind)
        .agentId(se.agentId())
        .entryUuid(se.entry().uuid())
        .toolUseId(toolUseId)
        .ts(se.entry().timestamp())
        .tool(tool)
        .messageHead(head(text));
  }

  /** The row of an API error entry, with the error details the entry carries. */
  private static ErrorEventRow apiErrorRow(Session s, SessionEntry se, AssistantEntry a) {
    JsonNode raw = a.raw();
    JsonNode status = raw.path("apiErrorStatus");
    JsonNode resetsAt = raw.path("quotaLimits").path("resetsAt");
    JsonNode noToolCall = raw.path("failedResponseHadNoToolCall");
    return ErrorEventRow.builder(s.id(), ErrorEventRow.Kind.API_ERROR)
        .agentId(se.agentId())
        .entryUuid(a.uuid())
        .ts(a.timestamp())
        .messageHead(head(assistantText(a)))
        .apiError(raw.path("apiError").asText(null))
        .apiErrorType(raw.path("apiErrorType").asText(null))
        .apiErrorStatus(status.canConvertToInt() ? status.intValue() : null)
        .limitKind(raw.path("apiErrorParams").path("limit_kind").asText(null))
        .quotaType(raw.path("quotaLimits").path("rateLimitType").asText(null))
        .quotaResetsAt(
            resetsAt.canConvertToLong() ? Instant.ofEpochSecond(resetsAt.longValue()) : null)
        .failedResponseHadNoToolCall(noToolCall.isBoolean() ? noToolCall.booleanValue() : null)
        .build();
  }

  /**
   * The part of a refused result's text between {@code toolRefusal.lead} and {@code
   * toolRefusal.advice}, or null when the text does not start with that lead.
   */
  private static String refusalReason(JsonNode refusal, String text) {
    String lead = refusal.path("lead").asText("");
    if (lead.isEmpty() || !text.startsWith(lead)) {
      return null;
    }
    String reason = text.substring(lead.length());
    String advice = refusal.path("advice").asText("");
    if (reason.endsWith(advice)) {
      reason = reason.substring(0, reason.length() - advice.length());
    }
    return head(reason);
  }

  /** The text on one line, at most {@value #HEAD_MAX} code points; null when there is none. */
  static String head(String text) {
    if (text == null) {
      return null;
    }
    String line = text.replaceAll("\\s*\\R\\s*", " ").strip();
    if (line.isEmpty()) {
      return null;
    }
    return Texts.head(line, HEAD_MAX);
  }
}
