package ccsa.core.model;

import java.nio.file.Path;

/**
 * Where an entry came from: enough to re-read its bytes later without keeping them in memory.
 *
 * @param file the JSONL file the entry was read from
 * @param lineNo 1-based line number in that file
 * @param byteOffset byte offset of the line start in that file
 * @param byteLength length of the line in bytes, without the line terminator
 */
public record SourcePos(Path file, long lineNo, long byteOffset, int byteLength) {}
