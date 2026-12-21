package ccsa.core.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * {@code type: "tool_result"}.
 *
 * @param toolUseId the {@code tool_use_id} this result answers
 * @param content the result payload: a JSON string, or an array of content blocks (may be null)
 * @param isError the {@code is_error} flag, false when absent
 * @param raw the block as read
 */
public record ToolResultBlock(String toolUseId, JsonNode content, boolean isError, ObjectNode raw)
    implements ContentBlock {}
