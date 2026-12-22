package ccsa.server.integration;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.store.Database;
import ccsa.store.Indexer;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

/**
 * A separate JVM that indexes a Claude config directory into a ccsa home, the way {@code ccsa
 * index} does. Used by the integration tests to run the CLI side concurrently with the server, and
 * to be killed in the middle of an ingest.
 *
 * <p>Arguments: {@code <home> <configDir> [pauseMillisPerSession]}. Prints one line per indexed
 * session and {@code DONE} at the end.
 */
public final class IndexerChildMain {

  private IndexerChildMain() {}

  public static void main(String[] args) throws Exception {
    Path home = Path.of(args[0]);
    Path cfg = Path.of(args[1]);
    long pauseMillis = args.length > 2 ? Long.parseLong(args[2]) : 0L;
    ExtractContext ctx =
        ExtractContext.of(
            System.getProperty("user.home"),
            cfg.toString(),
            new FileSystemRepoRootResolver(),
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    try (Database db = Database.open(home)) {
      Indexer indexer = new Indexer(db, ExtractorRegistry.load(), ctx, 1);
      indexer.index(
          cfg,
          false,
          line -> {
            System.out.println(line);
            System.out.flush();
            pause(pauseMillis);
          });
    }
    System.out.println("DONE");
    System.out.flush();
  }

  private static void pause(long millis) {
    if (millis <= 0) {
      return;
    }
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
