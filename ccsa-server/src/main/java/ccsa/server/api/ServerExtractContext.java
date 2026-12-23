package ccsa.server.api;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.PlanFile;
import ccsa.core.extract.PlanFileReader;
import ccsa.core.extract.RepoFileIndex;
import ccsa.core.extract.TodoFile;
import ccsa.core.extract.TodoFileReader;
import ccsa.server.config.CcsaProperties;
import ccsa.server.pattern.ServerPatterns;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The one way the server builds an {@link ExtractContext}, so that indexing, the digest and the
 * file rule preview and re-match classify a path the same way. It reads the configured Claude
 * config directory ({@code ccsa.config-dir}) and applies the server's pattern file.
 */
@Component
class ServerExtractContext {

  private static final Logger LOG = LoggerFactory.getLogger(ServerExtractContext.class);

  private final CcsaProperties props;
  private final ServerPatterns serverPatterns;

  ServerExtractContext(CcsaProperties props, ServerPatterns serverPatterns) {
    this.props = props;
    this.serverPatterns = serverPatterns;
  }

  /** A fresh context; the todo and plan files are read now. */
  ExtractContext create() {
    java.nio.file.Path config = props.claudeConfigDir();
    return ExtractContext.of(
            System.getProperty("user.home"),
            config.toString(),
            new FileSystemRepoRootResolver(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
        .withTodoFiles(todoFiles(config))
        .withPlanFiles(planFiles(config))
        .withRepoFiles(RepoFileIndex::of)
        .withPatterns(serverPatterns.patterns())
        .withFileRules(serverPatterns.fileRules());
  }

  private static List<PlanFile> planFiles(java.nio.file.Path config) {
    try {
      return PlanFileReader.read(config);
    } catch (IOException e) {
      LOG.warn("cannot read plans/ of the Claude config dir: {}", e.getMessage());
      return List.of();
    }
  }

  private static List<TodoFile> todoFiles(java.nio.file.Path config) {
    try {
      return TodoFileReader.read(config);
    } catch (IOException e) {
      LOG.warn("cannot read todos/ of the Claude config dir: {}", e.getMessage());
      return List.of();
    }
  }
}
