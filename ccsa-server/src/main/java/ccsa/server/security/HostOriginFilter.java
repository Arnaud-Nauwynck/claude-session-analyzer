package ccsa.server.security;

import ccsa.server.config.CcsaProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Protects a server bound to loopback, which needs no token, against web pages open in a browser on
 * the same machine. The {@code Host} must name loopback or one of {@code ccsa.allowed-hosts} (this
 * defeats DNS rebinding), and a write with an {@code Origin} must come from the server's own pages
 * or from {@code ccsa.cors-origin}. On a non-loopback bind the bearer token protects instead.
 */
@Component
public class HostOriginFilter extends OncePerRequestFilter {

  private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

  private final boolean active;
  private final Set<String> allowedHosts;
  private final String corsOrigin;
  private final ObjectMapper mapper;

  public HostOriginFilter(CcsaProperties props, Environment env, ObjectMapper mapper) {
    this.active = BearerTokenFilter.isLoopback(env.getProperty("server.address"));
    this.allowedHosts =
        props.allowedHosts().stream()
            .map(h -> h.trim().toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());
    this.corsOrigin = props.corsOrigin();
    this.mapper = mapper;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (active && !hostAllowed(request.getServerName())) {
      reject(response, "The Host header does not name this server (see ccsa.allowed-hosts).");
    } else if (active && !originAllowed(request)) {
      reject(response, "Writing from this Origin is not allowed (see ccsa.cors-origin).");
    } else {
      chain.doFilter(request, response);
    }
  }

  private boolean hostAllowed(String host) {
    if (host == null) {
      return false;
    }
    String name = host.toLowerCase(Locale.ROOT);
    return BearerTokenFilter.isLoopback(name) || allowedHosts.contains(name);
  }

  private boolean originAllowed(HttpServletRequest request) {
    String origin = request.getHeader(HttpHeaders.ORIGIN);
    if (origin == null
        || SAFE_METHODS.contains(request.getMethod().toUpperCase(Locale.ROOT))
        || origin.equalsIgnoreCase(corsOrigin)) {
      return true;
    }
    String host = request.getHeader(HttpHeaders.HOST);
    if (host == null) {
      host = request.getServerName() + ":" + request.getServerPort();
    }
    try {
      String authority = URI.create(origin).getRawAuthority();
      return authority != null && authority.equalsIgnoreCase(host);
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private void reject(HttpServletResponse response, String detail) throws IOException {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, detail);
    problem.setTitle(HttpStatus.FORBIDDEN.getReasonPhrase());
    response.setStatus(HttpStatus.FORBIDDEN.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.getWriter().write(mapper.writeValueAsString(problem));
  }
}
