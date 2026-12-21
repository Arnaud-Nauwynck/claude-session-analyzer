package ccsa.core.model;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** {@code type: "image"}. Only the raw JSON is kept; image bytes are not decoded. */
public record ImageBlock(ObjectNode raw) implements ContentBlock {}
