package ccsa.core.model;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A block type this model does not know yet (or a non-object element).
 *
 * @param type the {@code type} string, or null when absent
 * @param raw the block as read; a non-object element is wrapped as {@code {"value": ...}}
 */
public record UnknownBlock(String type, ObjectNode raw) implements ContentBlock {}
