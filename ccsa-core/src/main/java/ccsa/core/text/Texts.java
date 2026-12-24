package ccsa.core.text;

import com.fasterxml.jackson.databind.JsonNode;

/** Small text helpers. Lengths are counted in code points, so a surrogate pair is never split. */
public final class Texts {

  private Texts() {}

  /** The value of a text field of a JSON object; null without object, field or text value. */
  public static String text(JsonNode object, String name) {
    JsonNode value = object == null ? null : object.get(name);
    return value != null && value.isTextual() ? value.asText() : null;
  }

  /** The first {@code max} code points of the text; the text itself when it is not longer. */
  public static String head(String text, int max) {
    // length() is an upper bound of the number of code points
    if (text == null || text.length() <= max || text.codePointCount(0, text.length()) <= max) {
      return text;
    }
    return text.substring(0, text.offsetByCodePoints(0, max));
  }
}
