package ccsa.server.pattern;

import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Loads the user's pattern file when the server starts: the file named by {@value #FILE_PROPERTY},
 * or else the nearest {@code .ccsa/patterns.yaml} above the current directory. An unusable file
 * stops the startup; {@link PatternFailureAnalyzer} shows why.
 */
@Configuration(proxyBeanMethods = false)
public class PatternConfiguration {

  /** Property naming the pattern file. */
  public static final String FILE_PROPERTY = "ccsa.patterns.file";

  private static final Logger LOG = LoggerFactory.getLogger(PatternConfiguration.class);

  @Bean
  ServerPatterns serverPatterns(Environment env) {
    String file = env.getProperty(FILE_PROPERTY);
    ServerPatterns loaded =
        ServerPatterns.load(file == null || file.isBlank() ? null : Path.of(file), Path.of(""));
    loaded
        .source()
        .ifPresentOrElse(
            p -> LOG.info("Loaded {} patterns from {}", loaded.patterns().names().size(), p),
            () -> LOG.info("No pattern file found"));
    return loaded;
  }
}
