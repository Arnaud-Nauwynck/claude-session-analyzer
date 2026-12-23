package ccsa.server.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.Locale;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Decides whether a request may see unmasked secrets: only one made on this machine, to a server
 * bound to loopback. A bearer token does not count, because the secrets would cross the network.
 */
@Component
public class RevealPolicy {

  private final boolean boundToLoopback;

  public RevealPolicy(Environment env) {
    this.boundToLoopback = BearerTokenFilter.isLoopback(env.getProperty("server.address"));
  }

  /**
   * True when the server listens on loopback, the peer is loopback, the {@code Host} names loopback
   * (which defeats DNS rebinding) and no proxy says it forwards for someone else.
   */
  public boolean allows(HttpServletRequest request) {
    return boundToLoopback
        && isLoopbackPeer(request.getRemoteAddr())
        && BearerTokenFilter.isLoopback(request.getServerName())
        && Collections.list(request.getHeaderNames()).stream()
            .map(name -> name.toLowerCase(Locale.ROOT))
            .noneMatch(
                name ->
                    name.equals("forwarded")
                        || name.equals("x-real-ip")
                        || name.startsWith("x-forwarded-"));
  }

  private static boolean isLoopbackPeer(String address) {
    return address != null
        && (address.startsWith("127.")
            || address.equals("::1")
            || address.equals("0:0:0:0:0:0:0:1"));
  }
}
