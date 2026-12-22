package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.FileEventRow.Confidence;
import ccsa.core.extract.FileEventRow.Kind;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * E05: one {@link FileReadRow} per agent and path that a read or a scan touched. A filtered view of
 * E18: the read and scanned events are folded per path, in time order.
 *
 * <p>{@code linesRequested} is the {@code limit} of a Read call when it has one, and the whole-file
 * line count of the result otherwise (the numbered lines E18 reads from the result). Bash reads
 * have no requested count.
 */
public final class FileReadExtractor implements Extractor<FileReadRow> {

  public static final String ID = "E05";

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<FileReadRow> rowType() {
    return FileReadRow.class;
  }

  /** One event on a path, in the order it happened. */
  private record Item(
      Instant ts,
      String toolUseId,
      String entryUuid,
      String agentId,
      String absPath,
      String repoRelPath,
      Kind kind,
      boolean exact,
      Long linesRequested) {}

  @Override
  public Stream<FileReadRow> extract(Session s, ExtractContext ctx) {
    Map<String, ToolCall> callById = new HashMap<>();
    for (ToolCall c : ToolCalls.pair(s)) {
      if (c.name() != null) {
        callById.putIfAbsent(c.toolUseId(), c);
      }
    }
    List<Item> items = new ArrayList<>();
    for (FileEventRow e : new FileEventExtractor().extract(s, ctx).toList()) {
      if (e.kind() == Kind.READ || e.kind() == Kind.SCANNED) {
        items.add(
            new Item(
                e.ts(),
                e.toolUseId(),
                e.entryUuid(),
                e.agentId(),
                e.absPath(),
                e.repoRelPath(),
                e.kind(),
                e.confidence() == Confidence.EXACT,
                requestedLines(e, callById.get(e.toolUseId()))));
      }
    }
    return fold(s.id(), items).stream();
  }

  /** The lines a Read asked for: its {@code limit}, or the lines of the result when none. */
  private static Long requestedLines(FileEventRow e, ToolCall c) {
    if (e.kind() != Kind.READ) {
      return null;
    }
    if (c != null && "Read".equals(c.name()) && c.input() != null) {
      JsonNode limit = c.input().get("limit");
      if (limit != null && limit.isIntegralNumber()) {
        return limit.asLong();
      }
    }
    return e.lines();
  }

  /** The per-path state while folding the events of a session. */
  private static final class Acc {
    final String agentId;
    final String absPath;
    final String repoRelPath;
    Instant firstTs;
    Instant lastTs;
    String toolUseId;
    String entryUuid;
    long readCount;
    long scanCount;
    Long linesRequested;
    long exactEvents;
    long heuristicEvents;

    Acc(String agentId, String absPath, String repoRelPath) {
      this.agentId = agentId;
      this.absPath = absPath;
      this.repoRelPath = repoRelPath;
    }
  }

  private static List<FileReadRow> fold(String sessionId, List<Item> items) {
    items.sort(
        Comparator.comparing(Item::ts, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Item::toolUseId, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Item::absPath)
            .thenComparing(Item::kind));
    Map<String, Acc> accs = new LinkedHashMap<>();
    for (Item it : items) {
      String key = (it.agentId() == null ? "" : it.agentId()) + "|" + it.absPath();
      Acc a = accs.computeIfAbsent(key, k -> new Acc(it.agentId(), it.absPath(), it.repoRelPath()));
      if (a.firstTs == null && it.ts() != null) {
        a.firstTs = it.ts();
      }
      if (a.toolUseId == null) {
        a.toolUseId = it.toolUseId();
        a.entryUuid = it.entryUuid();
      }
      if (it.ts() != null) {
        a.lastTs = it.ts();
      }
      if (it.exact()) {
        a.exactEvents++;
      } else {
        a.heuristicEvents++;
      }
      if (it.kind() == Kind.READ) {
        a.readCount++;
        if (it.linesRequested() != null) {
          a.linesRequested =
              (a.linesRequested == null ? 0 : a.linesRequested) + it.linesRequested();
        }
      } else {
        a.scanCount++;
      }
    }
    List<FileReadRow> out = new ArrayList<>();
    for (Acc a : accs.values()) {
      out.add(
          new FileReadRow(
              sessionId,
              a.agentId,
              a.absPath,
              a.repoRelPath,
              a.readCount,
              a.scanCount,
              a.linesRequested,
              a.firstTs,
              a.lastTs,
              a.exactEvents,
              a.heuristicEvents,
              a.exactEvents == 0,
              a.toolUseId,
              a.entryUuid));
    }
    out.sort(
        Comparator.comparing(FileReadRow::firstTs, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(FileReadRow::absPath)
            .thenComparing(r -> r.agentId() == null ? "" : r.agentId()));
    return out;
  }
}
