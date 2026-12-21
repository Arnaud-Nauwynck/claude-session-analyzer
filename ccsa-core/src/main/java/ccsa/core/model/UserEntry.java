package ccsa.core.model;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * {@code type: "user"}: a prompt, or a tool result sent back to the model.
 *
 * @param toolUseResult the top-level {@code toolUseResult} object, or null when absent
 */
public record UserEntry(EntryHeader header, Message message, JsonNode toolUseResult)
    implements Entry {}
