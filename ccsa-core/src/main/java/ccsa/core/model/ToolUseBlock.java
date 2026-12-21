package ccsa.core.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** {@code type: "tool_use"}: an assistant's call to a tool. {@code input} is kept as JSON. */
public record ToolUseBlock(String id, String name, JsonNode input, ObjectNode raw)
    implements ContentBlock {}
