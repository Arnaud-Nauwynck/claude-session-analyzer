package ccsa.core.extract;

import java.time.Instant;

/**
 * A plan file from the Claude config {@code plans/} directory, read by the caller and handed to the
 * plan extractor through the extract context.
 *
 * @param path the absolute path of the file
 * @param mtime the last modification time of the file
 * @param content the file content, UTF-8 decoded
 */
public record PlanFile(String path, Instant mtime, String content) {}
