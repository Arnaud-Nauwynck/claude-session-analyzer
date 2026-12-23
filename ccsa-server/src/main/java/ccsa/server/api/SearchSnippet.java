package ccsa.server.api;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The excerpt of a search hit around its first matching word, as HTML: the text is escaped and each
 * matching word is wrapped in {@code <mark>}, the only markup in it.
 */
final class SearchSnippet {

  private static final int BEFORE = 80;
  private static final int LENGTH = 240;

  private SearchSnippet() {}

  static String of(String text, String query) {
    if (text == null) {
      return "";
    }
    Pattern words = words(query);
    int at = 0;
    if (words != null) {
      Matcher first = words.matcher(text);
      at = first.find() ? first.start() : 0;
    }
    int start = Math.max(0, at - BEFORE);
    int end = Math.min(text.length(), start + LENGTH);
    // Never cut a surrogate pair in two.
    if (start > 0 && Character.isLowSurrogate(text.charAt(start))) {
      start--;
    }
    if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) {
      end++;
    }
    StringBuilder out = new StringBuilder(start > 0 ? "…" : "");
    String window = text.substring(start, end);
    int done = 0;
    if (words != null) {
      Matcher m = words.matcher(window);
      while (m.find()) {
        escape(out, window.substring(done, m.start()));
        out.append("<mark>");
        escape(out, m.group());
        out.append("</mark>");
        done = m.end();
      }
    }
    escape(out, window.substring(done));
    return out.append(end < text.length() ? "…" : "").toString();
  }

  /** The words of the query as whole-word alternatives, or null when it has none. */
  private static Pattern words(String query) {
    List<String> words = new ArrayList<>();
    for (String word : query.split("[^\\p{L}\\p{N}]+")) {
      if (!word.isEmpty()) {
        words.add(Pattern.quote(word));
      }
    }
    return words.isEmpty()
        ? null
        : Pattern.compile(
            "(?<![\\p{L}\\p{N}])(?:" + String.join("|", words) + ")(?![\\p{L}\\p{N}])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
  }

  private static void escape(StringBuilder out, String s) {
    for (int i = 0; i < s.length(); i++) {
      char ch = s.charAt(i);
      switch (ch) {
        case '&' -> out.append("&amp;");
        case '<' -> out.append("&lt;");
        case '>' -> out.append("&gt;");
        case '"' -> out.append("&quot;");
        default -> out.append(ch);
      }
    }
  }
}
