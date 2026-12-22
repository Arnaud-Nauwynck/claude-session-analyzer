package ccsa.server.integration;

import ccsa.core.context.ExtractContext;
import ccsa.core.context.FileSystemRepoRootResolver;
import ccsa.core.extract.Extractor;
import ccsa.core.extract.ExtractorRegistry;
import ccsa.core.session.Session;
import ccsa.store.Database;
import ccsa.store.Indexer;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * A separate JVM that indexes a Claude config directory into a ccsa home, the way {@code ccsa
 * index} does. Used by the integration tests to run the CLI side concurrently with the server, and
 * to be killed in the middle of an ingest.
 *
 * <p>Arguments: {@code <home> <configDir> [pauseMillisPerSession]}. When the pause is positive, the
 * first extractor prints {@code extracting <sessionId>} for each session and then waits for the
 * pause before the session is written, so the ingest lasts long enough to be killed inside it.
 * Prints one line per indexed session and {@code DONE} at the end.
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
      Indexer indexer = new Indexer(db, pausingRegistry(pauseMillis), ctx, 1);
      indexer.index(
          cfg,
          false,
          line -> {
            System.out.println(line);
            System.out.flush();
          });
    }
    System.out.println("DONE");
    System.out.flush();
  }

  /** The loaded extractors; when pausing, the first one is wrapped to pause once per session. */
  private static ExtractorRegistry pausingRegistry(long pauseMillis) {
    List<Extractor<?>> all = new ArrayList<>(ExtractorRegistry.load().all());
    if (pauseMillis > 0 && !all.isEmpty()) {
      all.set(0, pausing(all.get(0), pauseMillis));
    }
    return ExtractorRegistry.of(all);
  }

  private static <R extends Record> Extractor<R> pausing(Extractor<R> inner, long millis) {
    return new Extractor<R>() {
      @Override
      public String id() {
        return inner.id();
      }

      @Override
      public Class<R> rowType() {
        return inner.rowType();
      }

      @Override
      public Stream<R> extract(Session session, ExtractContext ctx) {
        System.out.println("extracting " + session.id());
        System.out.flush();
        pause(millis);
        return inner.extract(session, ctx);
      }
    };
  }

  private static void pause(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
