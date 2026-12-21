package ccsa.core.model;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** {@code type: "thinking"}. Counted, but hidden by default in the UI. */
public record ThinkingBlock(String thinking, ObjectNode raw) implements ContentBlock {}
