package ccsa.server.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import org.springframework.web.util.UrlPathHelper;

/** The request path as the handler mapping sees it, for security decisions. */
final class RequestPaths {

  private RequestPaths() {}

  /**
   * The path within the application, percent-decoded, without matrix parameters or repeated slashes
   * and with {@code .} and {@code ..} resolved. The raw request URI must never be used to decide
   * access: {@code /%61pi} and {@code /api;x=1} reach the same handlers as {@code /api}.
   */
  static String normalized(HttpServletRequest request) {
    String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
    StringBuilder out = new StringBuilder();
    for (String segment : path.split("/")) {
      int semicolon = segment.indexOf(';');
      String name = semicolon < 0 ? segment : segment.substring(0, semicolon);
      if (name.isEmpty() || name.equals(".")) {
        continue;
      }
      if (name.equals("..")) {
        out.setLength(Math.max(0, out.lastIndexOf("/")));
      } else {
        out.append('/').append(name);
      }
    }
    return out.isEmpty() ? "/" : out.toString().toLowerCase(Locale.ROOT);
  }
}
