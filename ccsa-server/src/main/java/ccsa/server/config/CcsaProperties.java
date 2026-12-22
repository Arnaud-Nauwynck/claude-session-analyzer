package ccsa.server.config;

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
 */
@ConfigurationProperties(prefix = "ccsa")
public record CcsaProperties(
    String home,
    String token,
    @DefaultValue("http://localhost:4200") String corsOrigin,
    @DefaultValue("false") boolean showThinking) {}
