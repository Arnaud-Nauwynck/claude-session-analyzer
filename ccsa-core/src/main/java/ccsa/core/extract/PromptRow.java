package ccsa.core.extract;

import java.time.Instant;

/**
 * One row per user entry that is not only tool results (E08). Flags say what kind of message it is;
 * the UI filters meta, command and reminder messages by default, so none is dropped here.
 *
 * @param sessionId the session id
 * @param agentId the subagent id, or null for the main agent
 * @param entryUuid the uuid of the user entry
 * @param ts the timestamp, or null
 * @param text the text blocks concatenated, verbatim
 * @param length the length of {@code text} in code points
 * @param hasAttachments true when the message has image blocks
 * @param isMeta the entry's {@code isMeta} flag
 * @param isCommand true when the text holds a slash command or its output, such as {@code
 *     <command-name>} or {@code <local-command-stdout>}
 * @param isSystemReminder true when the text starts with a {@code <system-reminder>} wrapper
 * @param isCompactSummary true when the entry carries a compaction summary, not a prompt
 */
public record PromptRow(
    String sessionId,
    String agentId,
    String entryUuid,
    Instant ts,
    String text,
    int length,
    boolean hasAttachments,
    boolean isMeta,
    boolean isCommand,
    boolean isSystemReminder,
    boolean isCompactSummary) {}
