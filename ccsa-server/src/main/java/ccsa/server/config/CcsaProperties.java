package ccsa.server.config;

import ccsa.store.Database;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Server settings under the {@code ccsa} prefix.
 *
 * @param home ccsa home directory (the H2 database lives under it); null means {@code ccsa.home},
 *     else {@code CCSA_HOME}, else {@code ~/.ccsa}
 * @param token bearer token required when the server is bound to a non-loopback address; null means
 *     one is generated and logged at startup
 * @param corsOrigin the one web origin allowed to call {@code /api/**} from a browser
 * @param showThinking whether thinking block text may be shown; off by default (opt-in)
 * @param configDir the Claude config directory that "Re-index now" reads; null means {@code
 *     CLAUDE_CONFIG_DIR}, else {@code ~/.claude}
 * @param allowedHosts {@code Host} names accepted besides the loopback ones when the server is
 *     bound to loopback, for example behind a local reverse proxy
 */
@ConfigurationProperties(prefix = "ccsa")
public record CcsaProperties(
    String home,
    String token,
    @DefaultValue("http://localhost:4200") String corsOrigin,
    @DefaultValue("false") boolean showThinking,
    String configDir,
    @DefaultValue List<String> allowedHosts) {

  /** The ccsa home in effect. */
  public Path homeDir() {
    return home == null || home.isBlank() ? Database.defaultHome() : Path.of(home);
  }

  /** The Claude config directory in effect. */
  public Path claudeConfigDir() {
    if (configDir != null && !configDir.isBlank()) {
      return Path.of(configDir).toAbsolutePath();
    }
    String env = System.getenv("CLAUDE_CONFIG_DIR");
    return env != null && !env.isBlank()
        ? Path.of(env).toAbsolutePath()
        : Path.of(System.getProperty("user.home"), ".claude");
  }
}
