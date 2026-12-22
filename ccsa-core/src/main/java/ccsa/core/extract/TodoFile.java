package ccsa.core.extract;

import java.time.Instant;

/**
 * A {@code todos/<sessionId>-agent-<agentId>.json} file of the Claude config dir, read by the
 * caller and handed to the task cross-check through the extract context (E09).
 *
 * @param path the absolute path of the file
 * @param sessionId the session the file belongs to
 * @param agentId the subagent id, or null for the main agent
 * @param mtime the last modification time of the file
 * @param content the file content, UTF-8 decoded: a JSON array of todos as in TodoWrite
 */
public record TodoFile(
    String path, String sessionId, String agentId, Instant mtime, String content) {}
