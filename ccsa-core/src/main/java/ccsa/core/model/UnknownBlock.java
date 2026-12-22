package ccsa.core.model;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A block type this model does not know yet (or a non-object element).
 *
 * @param type the {@code type} string, or null when absent
 * @param raw the block as read; a non-object element is wrapped as {@code {"value": ...}}
 * @param wrapped true when {@code raw} is that wrapper around a non-object element, so the original
 *     element can be re-emitted exactly (an object that merely has a {@code value} key is not
 *     wrapped)
 */
public record UnknownBlock(String type, ObjectNode raw, boolean wrapped) implements ContentBlock {

  /** An unwrapped block: the source element was a JSON object. */
  public UnknownBlock(String type, ObjectNode raw) {
    this(type, raw, false);
  }
}
