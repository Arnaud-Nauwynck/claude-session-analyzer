package ccsa.core.extract;

import ccsa.core.capture.CaptureLog;
import ccsa.core.context.ExtractContext;
import ccsa.core.context.NormalizedPath;
import ccsa.core.extract.FileEventRow.Confidence;
import ccsa.core.extract.FileEventRow.Kind;
import ccsa.core.extract.ModifiedFileRow.Op;
import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * E04: one {@link ModifiedFileRow} per agent and path that a write or delete touched. A filtered
 * view of E18: the written and deleted events are folded per path, in time order. Two facts come
 * from the tool calls themselves: the failed write attempts (E18 keeps successful calls only), and
 * the {@code toolUseResult.type} of a Write, which says {@code create} or {@code update}.
 *
 * <p>Operation: DELETE when the last event on the path is a delete; CREATE when the first write
 * made a new file, that is a Write never preceded by a read, write or delete of the path in the
 * session; UPDATE otherwise.
 */
public final class ModifiedFilesExtractor implements Extractor<ModifiedFileRow> {

  public static final String ID = "E04";

  private static final Set<String> WRITE_TOOLS =
      Set.of("Edit", "MultiEdit", "Write", "NotebookEdit");

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<ModifiedFileRow> rowType() {
    return ModifiedFileRow.class;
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
      String tool,
      boolean exact,
      boolean failed,
      Long linesAdded,
      Long linesRemoved,
      String createdHint) {}

  @Override
  public Stream<ModifiedFileRow> extract(Session s, ExtractContext ctx) {
    List<Item> items = new ArrayList<>();
    for (FileEventRow e : new FileEventExtractor().extract(s, ctx).toList()) {
      if (e.kind() == Kind.READ || e.kind() == Kind.WRITTEN || e.kind() == Kind.DELETED) {
        items.add(
            new Item(
                e.ts(),
                e.toolUseId(),
                e.entryUuid(),
                e.agentId(),
                e.absPath(),
                e.repoRelPath(),
                e.kind(),
                e.tool(),
                e.confidence() == Confidence.EXACT,
                false,
                e.linesAdded(),
                e.linesRemoved(),
                null));
      }
    }
    Map<String, ToolCall> callById = new LinkedHashMap<>();
    for (ToolCall c : ToolCalls.pair(s)) {
      if (c.name() != null) {
        callById.putIfAbsent(c.toolUseId(), c);
      }
    }
    for (ToolCall c : callById.values()) {
      if (WRITE_TOOLS.contains(c.name()) && c.result() != null && c.result().isError()) {
        NormalizedPath np = path(s, ctx, c);
        if (np != null) {
          items.add(
              new Item(
                  c.timestamp(),
                  c.toolUseId(),
                  c.entryUuid(),
                  c.agentId(),
                  np.absolute(),
                  np.repoRelative(),
                  Kind.WRITTEN,
                  c.name(),
                  true,
                  true,
                  null,
                  null,
                  null));
        }
      }
    }
    // The hook saw whether the file was there before the Bash call.
    Map<String, String> captured = new LinkedHashMap<>();
    for (BashSideEffectRow r : new BashSideEffectExtractor().extract(s, ctx).toList()) {
      if (r.scope() == CaptureLog.Scope.CALL && r.op() != CaptureLog.Op.DELETED) {
        captured.put(
            r.toolUseId() + "|" + r.absPath(),
            r.op() == CaptureLog.Op.CREATED ? "create" : "update");
      }
    }
    // Write results say whether the file was created or updated.
    List<Item> hinted = new ArrayList<>();
    for (Item it : items) {
      ToolCall c = callById.get(it.toolUseId());
      String hint = captured.get(it.toolUseId() + "|" + it.absPath());
      if (hint == null && c != null) {
        hint = createdHint(c);
      }
      hinted.add(
          new Item(
              it.ts(),
              it.toolUseId(),
              it.entryUuid(),
              it.agentId(),
              it.absPath(),
              it.repoRelPath(),
              it.kind(),
              it.tool(),
              it.exact(),
              it.failed(),
              it.linesAdded(),
              it.linesRemoved(),
              hint));
    }
    hinted.sort(
        Comparator.comparing(Item::ts, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Item::toolUseId, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Item::absPath)
            .thenComparing(Item::kind));
    return fold(s.id(), hinted).stream();
  }

  private static String createdHint(ToolCall c) {
    JsonNode tur = c.toolUseResult();
    JsonNode type = tur == null ? null : tur.get("type");
    return type != null && type.isTextual() ? type.asText() : null;
  }

  private static NormalizedPath path(Session s, ExtractContext ctx, ToolCall c) {
    JsonNode in = c.input();
    if (in == null || s.cwd() == null) {
      return null;
    }
    String raw = text(in, "file_path");
    if (raw == null) {
      raw = text(in, "notebook_path");
    }
    if (raw == null || raw.isBlank()) {
      return null;
    }
    return ctx.normalizePath(raw, c.cwdOr(s.cwd()), null, s.cwd());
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
    long editCount;
    boolean failed;
    long linesAdded;
    long linesRemoved;
    long exactEvents;
    long heuristicEvents;
    boolean created;
    boolean createdDecided;
    boolean lastIsDelete;

    Acc(String agentId, String absPath, String repoRelPath) {
      this.agentId = agentId;
      this.absPath = absPath;
      this.repoRelPath = repoRelPath;
    }

    Op op() {
      if (lastIsDelete) {
        return Op.DELETE;
      }
      return created ? Op.CREATE : Op.UPDATE;
    }
  }

  private static List<ModifiedFileRow> fold(String sessionId, List<Item> items) {
    Map<String, Acc> accs = new LinkedHashMap<>();
    Set<String> touched = new HashSet<>();
    for (Item it : items) {
      if (it.kind() == Kind.READ) {
        touched.add(it.absPath());
        continue;
      }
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
      boolean writeLike = it.kind() == Kind.WRITTEN;
      // A failed write changed nothing, so it says nothing about whether the file existed.
      if (writeLike && !it.failed() && !a.createdDecided) {
        a.created = wouldCreate(it, touched);
        a.createdDecided = true;
      }
      if (it.failed()) {
        a.failed = true;
      } else if (it.kind() == Kind.WRITTEN) {
        a.editCount++;
        a.linesAdded += it.linesAdded() == null ? 0 : it.linesAdded();
        a.linesRemoved += it.linesRemoved() == null ? 0 : it.linesRemoved();
        a.lastIsDelete = false;
        touched.add(it.absPath());
      } else if (it.kind() == Kind.DELETED) {
        a.lastIsDelete = true;
        touched.add(it.absPath());
      }
    }
    List<ModifiedFileRow> out = new ArrayList<>();
    for (Acc a : accs.values()) {
      out.add(
          new ModifiedFileRow(
              sessionId,
              a.agentId,
              a.absPath,
              a.repoRelPath,
              a.op(),
              a.editCount,
              a.failed,
              a.linesAdded,
              a.linesRemoved,
              a.firstTs,
              a.lastTs,
              a.exactEvents,
              a.heuristicEvents,
              a.exactEvents == 0,
              a.toolUseId,
              a.entryUuid));
    }
    out.sort(
        Comparator.comparing(
                ModifiedFileRow::firstTs, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(ModifiedFileRow::absPath)
            .thenComparing(r -> r.agentId() == null ? "" : r.agentId()));
    return out;
  }

  /** Whether a write creates the file: a Write, not preceded by any touch of the path. */
  private static boolean wouldCreate(Item it, Set<String> touched) {
    if (it.createdHint() != null) {
      return it.createdHint().equals("create");
    }
    return "Write".equals(it.tool()) && !touched.contains(it.absPath());
  }

  private static String text(JsonNode in, String field) {
    JsonNode v = in.get(field);
    return v != null && v.isTextual() ? v.asText() : null;
  }
}
