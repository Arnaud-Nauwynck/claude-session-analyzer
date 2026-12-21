package ccsa.core.model;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** {@code type: "text"}. */
public record TextBlock(String text, ObjectNode raw) implements ContentBlock {}
