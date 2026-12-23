package ccsa.server.security;

import ccsa.server.config.CcsaProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Requires {@code Authorization: Bearer <token>} on the API when the server is bound to a
 * non-loopback address. On loopback the filter is inactive, so local use needs no token.
 *
 * <p>The protected paths are {@code /api/**}, {@code /v3/api-docs/**} and the actuator endpoints
 * other than {@code /actuator/health}. CORS preflight requests (OPTIONS) pass through.
 */
@Component
public class BearerTokenFilter extends OncePerRequestFilter {

  private static final Logger LOG = LoggerFactory.getLogger(BearerTokenFilter.class);
  private static final String BEARER = "Bearer ";

  private final boolean required;
  private final byte[] token;
  private final ObjectMapper mapper;

  public BearerTokenFilter(CcsaProperties props, Environment env, ObjectMapper mapper) {
    this.mapper = mapper;
    String address = env.getProperty("server.address");
    this.required = !isLoopback(address);
    if (!required) {
      this.token = null;
      return;
    }
    String configured = props.token();
    if (configured == null || configured.isBlank()) {
      byte[] random = new byte[32];
      new SecureRandom().nextBytes(random);
      configured = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
      LOG.warn(
          "Bound to non-loopback address {} without ccsa.token; generated API token: {}",
          address,
          configured);
    } else {
      LOG.info(
          "Bound to non-loopback address {}; API requires the configured bearer token", address);
    }
    this.token = configured.getBytes(StandardCharsets.UTF_8);
  }

  /** True for the loopback names and literal addresses; null (Tomcat's default) is not. */
  static boolean isLoopback(String address) {
    if (address == null) {
      return false;
    }
    return switch (address.trim()) {
      case "127.0.0.1", "::1", "[::1]", "localhost" -> true;
      default -> false;
    };
  }

  /**
   * Whether the request needs a token. {@code path} is the {@link RequestPaths#normalized
   * normalised} path. Anything but reading needs one; reading is open only for the health endpoint
   * and the static files of the UI.
   */
  static boolean isProtected(String method, String path) {
    if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)) {
      return true;
    }
    if (isUnder(path, "/api") || isUnder(path, "/v3")) {
      return true;
    }
    return isUnder(path, "/actuator") && !isHealth(path);
  }

  private static boolean isUnder(String path, String root) {
    return path.equals(root) || path.startsWith(root + "/");
  }

  private static boolean isHealth(String path) {
    return path.equals("/actuator/health") || path.startsWith("/actuator/health/");
  }

  boolean isRequired() {
    return required;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (!required
        || "OPTIONS".equalsIgnoreCase(request.getMethod())
        || !isProtected(request.getMethod(), RequestPaths.normalized(request))
        || presentedTokenMatches(request.getHeader(HttpHeaders.AUTHORIZATION))) {
      chain.doFilter(request, response);
      return;
    }
    reject(response);
  }

  private boolean presentedTokenMatches(String header) {
    if (header == null || !header.startsWith(BEARER)) {
      return false;
    }
    byte[] presented = header.substring(BEARER.length()).trim().getBytes(StandardCharsets.UTF_8);
    return MessageDigest.isEqual(token, presented);
  }

  private void reject(HttpServletResponse response) throws IOException {
    ProblemDetail problem =
        ProblemDetail.forStatusAndDetail(
            HttpStatus.UNAUTHORIZED, "A valid bearer token is required for this server.");
    problem.setTitle(HttpStatus.UNAUTHORIZED.getReasonPhrase());
    response.setStatus(HttpStatus.UNAUTHORIZED.value());
    response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.getWriter().write(mapper.writeValueAsString(problem));
  }
}
