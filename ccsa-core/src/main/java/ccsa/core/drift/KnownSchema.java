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

  /**
   * Entry types that Claude Code writes but ccsa deliberately does not map yet. They are kept raw
   * and still listed in the report, marked as acknowledged, but they do not count as drift, so the
   * nightly drift job fails only on types, block types or fields that are new. Remove a type from
   * this set once it is mapped.
   */
  static final Set<String> ACKNOWLEDGED_ENTRY_TYPES =
      Set.of(
          "agent-name",
          "ai-title",
          "api-request",
          "api-request-blob",
          "api-request-route",
          "api-request-shape",
          "atis-latch",
          "attachment",
          "call-started",
          "continued-in",
          "cost-state",
          "data-flow-records",
          "derived-from",
          "file-history-delta",
          "file-history-snapshot",
          "last-prompt",
          "mode",
          "permission-mode",
          "queue-operation",
          "session-owner",
          "tools-used");

  /** Content block types that {@link ccsa.core.model.EntryParser} maps to a typed block. */
  static final Set<String> BLOCK_TYPES =
      Set.of("text", "thinking", "tool_use", "tool_result", "image");

  /**
   * Content block types that Claude Code writes but ccsa does not map yet. Kept raw and listed in
   * the report as acknowledged, but not counted as drift. Remove a type once it is mapped.
   */
  static final Set<String> ACKNOWLEDGED_BLOCK_TYPES = Set.of("tool_addition");

  /**
   * Fields that Claude Code writes on known entry types (dotted {@code type.field}, or {@code
   * type.message.field} for fields of {@code message}) that ccsa does not map yet. Listed in the
   * report as acknowledged, but not counted as drift. Seen on the real redacted corpus; a field not
   * in this set is new drift. Remove a field once it is mapped.
   */
  static final Set<String> ACKNOWLEDGED_FIELDS =
      Set.of(
          // user
          "user.dataFlowOn",
          "user.interruptedByCancel",
          "user.interruptedMessageId",
          "user.invokedSkill",
          "user.mcpCallNotReadOnly",
          "user.origin",
          "user.permissionDecision",
          "user.promptSource",
          "user.queueSkipAttachments",
          "user.queueSkipSlashCommands",
          "user.queueTranscriptOnly",
          "user.rowSource",
          "user.sandboxed",
          "user.sentAtMs",
          "user.serverClassifierContext",
          "user.session_id",
          "user.toolDenialKind",
          "user.toolResultRemedy",
          "user.toolResultScreened",
          "user.turnCompanion",
          "user.turnOrigin",
          "user.turnPosition",
          "user.toolEndsTurn",
          "user.turnPromptId",
          "user.acceptedSuggestion",
          "user.mcpMeta",
          "user.sourceToolUseID",
          "user.toolCallEnded",
          "user.toolResultWriteKind",
          // assistant
          "assistant.advisorModel",
          "assistant.apiBlockIndex",
          "assistant.apiError",
          "assistant.apiErrorParams",
          "assistant.apiErrorStatus",
          "assistant.apiErrorType",
          "assistant.failedResponseHadNoToolCall",
          "assistant.quotaLimits",
          "assistant.requestSessionId",
          "assistant.attributionAgent",
          "assistant.attributionMcpServer",
          "assistant.attributionMcpTool",
          "assistant.attributionSkill",
          "assistant.dataFlowOn",
          "assistant.effort",
          "assistant.madeBy",
          "assistant.perTurnEffort",
          "assistant.promptCacheRequested",
          "assistant.requestRef",
          "assistant.requestedModel",
          "assistant.serverClassifierRequest",
          "assistant.session_id",
          "assistant.staysIfReplyIsCut",
          "assistant.thinkingDisplay",
          "assistant.thinkingDurationMs",
          "assistant.toolInputStreamMs",
          "assistant.wireIngestContext",
          "assistant.wireToolInputs",
          // system
          "system.commandRun",
          "system.dataFlowOn",
          "system.isDisplayOnly",
          "system.pendingBackgroundAgentCount",
          "system.tag",
          // assistant message
          "assistant.message.container",
          "assistant.message.context_management",
          "assistant.message.diagnostics",
          "assistant.message.input_transformations",
          "assistant.message.stop_details");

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
          "isCompactSummary",
          "sessionKind");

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
                      "todos",
                      "toolDenialAskedLater",
                      "toolRefusal")),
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
