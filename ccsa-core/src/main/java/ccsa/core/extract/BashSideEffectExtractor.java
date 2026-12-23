package ccsa.core.extract;

import ccsa.core.capture.CaptureLog.Change;
import ccsa.core.capture.CaptureLog.Scope;
import ccsa.core.context.ExtractContext;
import ccsa.core.context.NormalizedPath;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * E15: the capture log of the session joined to its Bash calls, by {@code toolUseId}. A change
 * without an id goes to the call with the same command that is nearest in time, at most {@link
 * #JOIN_WINDOW} away.
 */
public final class BashSideEffectExtractor implements Extractor<BashSideEffectRow> {

  public static final String ID = "E15";

  /** How far from a call a change without id may be recorded and still belong to it. */
  static final Duration JOIN_WINDOW = Duration.ofSeconds(60);

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<BashSideEffectRow> rowType() {
    return BashSideEffectRow.class;
  }

  @Override
  public Stream<BashSideEffectRow> extract(Session s, ExtractContext ctx) {
    List<Change> changes = ctx.captures().apply(s.id()).changes();
    if (changes.isEmpty()) {
      return Stream.empty();
    }
    Map<String, ToolCall> bash = new LinkedHashMap<>();
    for (ToolCall c : ToolCalls.pair(s)) {
      if ("Bash".equals(c.name()) && c.toolUseId() != null) {
        bash.putIfAbsent(c.toolUseId(), c);
      }
    }
    Set<BashSideEffectRow> rows = new LinkedHashSet<>();
    for (Change change : changes) {
      ToolCall call = null;
      if (change.scope() == Scope.CALL) {
        call = change.toolUseId() != null ? bash.get(change.toolUseId()) : nearest(bash, change);
      }
      // Without a cwd there is no repo, and the path stays as captured.
      NormalizedPath path =
          s.cwd() == null ? null : ctx.normalizePath(change.path(), s.cwd(), null, s.cwd());
      String command = call == null ? null : command(call);
      rows.add(
          new BashSideEffectRow(
              s.id(),
              call == null ? null : call.agentId(),
              call == null ? change.toolUseId() : call.toolUseId(),
              call == null ? null : call.entryUuid(),
              command != null ? command : change.command(),
              path == null ? change.path() : path.absolute(),
              path == null ? null : path.repoRelative(),
              change.op(),
              change.scope(),
              change.ts()));
    }
    Comparator<String> text = Comparator.nullsLast(Comparator.naturalOrder());
    return rows.stream()
        .sorted(
            Comparator.comparing(BashSideEffectRow::scope)
                .thenComparing(
                    BashSideEffectRow::ts, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(BashSideEffectRow::toolUseId, text)
                .thenComparing(BashSideEffectRow::absPath)
                .thenComparing(BashSideEffectRow::op));
  }

  /** The Bash call with the change's command that ran closest to it, or null. */
  private static ToolCall nearest(Map<String, ToolCall> bash, Change change) {
    if (change.command() == null || change.ts() == null) {
      return null;
    }
    ToolCall best = null;
    Duration bestDistance = null;
    for (ToolCall c : bash.values()) {
      if (c.timestamp() == null || !change.command().equals(command(c))) {
        continue;
      }
      Duration distance = distance(change.ts(), c);
      if (distance.compareTo(JOIN_WINDOW) <= 0
          && (bestDistance == null || distance.compareTo(bestDistance) < 0)) {
        best = c;
        bestDistance = distance;
      }
    }
    return best;
  }

  /** The time from {@code ts} to the span of the call, zero inside it. */
  private static Duration distance(Instant ts, ToolCall c) {
    Instant start = c.timestamp();
    Instant end = c.resultTimestamp() == null ? start : c.resultTimestamp();
    if (ts.isBefore(start)) {
      return Duration.between(ts, start);
    }
    return ts.isAfter(end) ? Duration.between(end, ts) : Duration.ZERO;
  }

  private static String command(ToolCall c) {
    JsonNode v = c.input() == null ? null : c.input().get("command");
    return v != null && v.isTextual() ? v.asText() : null;
  }
}
