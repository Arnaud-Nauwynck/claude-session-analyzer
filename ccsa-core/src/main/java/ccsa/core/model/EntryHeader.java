package ccsa.core.model;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;

/**
 * Fields common to every entry. Any field absent in the source is null (or false for {@code
 * isSidechain}); {@code raw} always holds the complete source object.
 */
public record EntryHeader(
    String type,
    String uuid,
    String parentUuid,
    String sessionId,
    Instant timestamp,
    String cwd,
    String gitBranch,
    String version,
    boolean isSidechain,
    String agentId,
    SourcePos pos,
    ObjectNode raw) {}
