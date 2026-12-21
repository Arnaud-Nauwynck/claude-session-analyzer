package ccsa.core.model;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * {@code type: "system"}, e.g. {@code subtype: "compact_boundary"}.
 *
 * @param subtype the {@code subtype} string, or null when absent
 * @param compactMetadata the {@code compactMetadata} object of a compact boundary, or null
 */
public record SystemEntry(EntryHeader header, String subtype, JsonNode compactMetadata)
    implements Entry {}
