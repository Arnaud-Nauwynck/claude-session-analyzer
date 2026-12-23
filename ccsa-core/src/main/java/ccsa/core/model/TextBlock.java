package ccsa.core.model;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** {@code type: "text"}. A missing or null text is the empty string. */
public record TextBlock(String text, ObjectNode raw) implements ContentBlock {
  public TextBlock {
    text = text == null ? "" : text;
  }
}
