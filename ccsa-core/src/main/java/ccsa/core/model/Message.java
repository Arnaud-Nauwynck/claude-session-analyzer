package ccsa.core.model;

import java.util.List;

/**
 * The {@code message} object of a user or assistant entry.
 *
 * @param role {@code user} or {@code assistant}, or null when absent
 * @param id the API message id ({@code message.id}), or null
 * @param model the model name, or null
 * @param usage token counts, {@link TokenUsage#ZERO} when absent
 * @param content the content blocks; a plain-string content becomes one {@link TextBlock}
 */
public record Message(
    String role, String id, String model, TokenUsage usage, List<ContentBlock> content) {

  public Message {
    content = List.copyOf(content);
  }

  /** The text blocks put together, or null when there is none. */
  public String text() {
    StringBuilder sb = new StringBuilder();
    boolean any = false;
    for (ContentBlock block : content) {
      if (block instanceof TextBlock t && t.text() != null) {
        sb.append(t.text());
        any = true;
      }
    }
    return any ? sb.toString() : null;
  }
}
