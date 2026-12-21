package ccsa.core.drift;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The JSON shape this version of ccsa understands. Anything outside it is schema drift. Lists are
 * maintained by hand: add a field here once it is mapped or deliberately ignored.
 */
final class KnownSchema {

  /** Entry types that {@link ccsa.core.model.EntryParser} maps to a typed entry. */
  static final Set<String> ENTRY_TYPES = Set.of("user", "assistant", "system", "summary");

  /** Content block types that {@link ccsa.core.model.EntryParser} maps to a typed block. */
  static final Set<String> BLOCK_TYPES =
      Set.of("text", "thinking", "tool_use", "tool_result", "image");

  /** Fields of {@code message} on user and assistant entries. */
  static final Set<String> MESSAGE_FIELDS =
      Set.of("role", "id", "type", "model", "content", "usage", "stop_reason", "stop_sequence");

  private static final Set<String> HEADER_FIELDS =
      Set.of(
          "type",
          "uuid",
          "parentUuid",
          "sessionId",
          "timestamp",
          "cwd",
          "gitBranch",
          "version",
          "isSidechain",
          "agentId",
          "userType",
          "entrypoint",
          "slug",
          "requestId",
          "isMeta",
          "promptId",
          "permissionMode",
          "logicalParentUuid",
          "level",
          "durationMs",
          "isCompactSummary");

  private static final Map<String, Set<String>> ENTRY_FIELDS =
      Map.of(
          "user",
              with(
                  Set.of(
                      "message",
                      "toolUseResult",
                      "sourceToolAssistantUUID",
                      "isVisibleInTranscriptOnly",
                      "thinkingMetadata",
                      "todos")),
          "assistant", with(Set.of("message", "isApiErrorMessage", "error")),
          "system",
              with(
                  Set.of(
                      "subtype",
                      "content",
                      "compactMetadata",
                      "toolUseID",
                      "hookCount",
                      "hookErrors",
                      "stopReason",
                      "preventedContinuation",
                      "messageCount")),
          "summary", with(Set.of("summary", "leafUuid")));

  private KnownSchema() {}

  /** Known top-level fields of an entry of a known type. */
  static Set<String> entryFields(String entryType) {
    return ENTRY_FIELDS.get(entryType);
  }

  private static Set<String> with(Set<String> extra) {
    Set<String> all = new HashSet<>(HEADER_FIELDS);
    all.addAll(extra);
    return Set.copyOf(all);
  }
}
