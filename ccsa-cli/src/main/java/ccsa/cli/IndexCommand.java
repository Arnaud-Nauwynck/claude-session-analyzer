package ccsa.cli;

import ccsa.core.extract.ExtractorRegistry;
import ccsa.store.Archive;
import ccsa.store.Database;
import ccsa.store.Indexer;
import ccsa.store.SessionWatcher;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code ccsa index}: indexes the local sessions into the database. Incremental by default: a
 * session is parsed again only when one of its files changed (see {@link Indexer}).
 *
 * <p>With {@code --watch} the command keeps running after the first index and re-indexes as the
 * session files change (see {@link SessionWatcher}), until Ctrl-C.
 *
 * <p>Exit codes: 0 done; 1 failure, including sessions that could not be indexed; usage errors exit
 * 2 (picocli). Never writes under the Claude config directory.
 */
@Command(
    name = "index",
    mixinStandardHelpOptions = true,
    description =
        "Index the local Claude sessions into the database. Incremental: unchanged sessions are"
            + " skipped. --rebuild clears the indexed data and reads every session again."
            + " --watch keeps running and re-indexes sessions as their files change."
            + " Exit codes: 0 done, 1 failure (or sessions that could not be indexed).")
final class IndexCommand implements Callable<Integer> {

  static final int EXIT_OK = 0;
  static final int EXIT_FAILURE = 1;
  static final int EXIT_USAGE = 2;

  /** Quiet time before a changed session file is re-indexed (debounced to 1 s per file). */
  static final Duration WATCH_DEBOUNCE = SessionWatcher.DEFAULT_DEBOUNCE;

  /** Interval of the polling scan with {@code --poll} (every 2 s). */
  static final Duration WATCH_POLL_INTERVAL = SessionWatcher.DEFAULT_POLL_INTERVAL;

  @Option(
      names = "--config-dir",
      paramLabel = "DIR",
      description =
          "Claude config directory holding projects/ (default: $CLAUDE_CONFIG_DIR, else"
              + " ~/.claude)")
  Path configDir;

  @Option(
      names = "--home",
      paramLabel = "DIR",
      description = "ccsa home holding db/ (default: $CCSA_HOME, else ~/.ccsa)")
  Path home;

  @Option(
      names = "--patterns",
      paramLabel = "FILE",
      description =
          "Pattern file whose patterns, match mode and file rules are applied to the indexed calls"
              + " (default: the nearest .ccsa/patterns.yaml above the current directory, as the"
              + " server does). Unchanged sessions keep their matches: add --rebuild after changing"
              + " the file.")
  Path patternsFile;

  @Option(
      names = "--rebuild",
      description = "Clear the indexed data first and read every session from its JSONL file")
  boolean rebuild;

  @Option(
      names = "--no-archive",
      description =
          "Do not copy the indexed files, compressed, to the archive directory"
              + " (default: archive on, under <home>/archive)")
  boolean noArchive;

  @Option(
      names = "--watch",
      description =
          "After the first index, keep running and re-index the sessions whose files"
              + " change (debounced per file). Stop with Ctrl-C.")
  boolean watch;

  @Option(
      names = "--poll",
      description =
          "With --watch: compare file sizes and mtimes every 2 s instead of using the"
              + " file system watch service (the default on macOS)")
  boolean poll;

  @Override
  public Integer call() {
    if (poll && !watch) {
      System.err.println("ccsa index: --poll needs --watch");
      return EXIT_USAGE;
    }
    Path cfg = (configDir != null ? configDir : DriftCommand.defaultConfigDir()).toAbsolutePath();
    Path dir = home != null ? home : Database.defaultHome();
    // Loaded before the database is touched, so that an invalid file changes nothing.
    RunPatterns.Loaded patterns = RunPatterns.load("index", patternsFile, null);
    if (!patterns.ok()) {
      return patterns.exitCode();
    }
    // A bulk write (the first index, or --rebuild) leaves most of the file as free space that H2
    // does not return on its own; it is compacted once the database is closed.
    boolean bulkWrite = rebuild || !Files.exists(Database.dbFile(dir));
    int exit;
    try (Database db = Database.open(dir)) {
      Archive archive = noArchive ? null : new Archive(dir.resolve("archive"));
      Indexer indexer =
          new Indexer(
              db,
              ExtractorRegistry.load(),
              CliContext.forConfigDir(cfg)
                  .withPatterns(patterns.patterns())
                  .withFileRules(patterns.fileRules()),
              Runtime.getRuntime().availableProcessors(),
              archive);
      if (watch) {
        return watchLoop(indexer, cfg, Files.createDirectories(db.home().resolve("capture")));
      }
      Indexer.Report r = indexer.index(cfg, rebuild, System.out::println);
      printReport(r);
      exit = r.sessionsFailed() == 0 ? EXIT_OK : EXIT_FAILURE;
    } catch (IOException e) {
      System.err.println("ccsa index: " + e.getMessage());
      return EXIT_FAILURE;
    }
    if (bulkWrite && exit == EXIT_OK) {
      compactAfterBulkWrite(dir);
    }
    return exit;
  }

  /**
   * Compacts the closed database. A refusal (another process, such as the server, holds the file)
   * is reported but does not fail the index, which has already been written.
   */
  private static void compactAfterBulkWrite(Path dir) {
    try {
      if (Database.compact(dir)) {
        System.out.println("ccsa index: compacted " + Database.dbFile(dir));
      }
    } catch (Database.DatabaseInUseException e) {
      System.out.println("ccsa index: compaction skipped: " + e.getMessage());
    } catch (SQLException e) {
      System.err.println("ccsa index: compaction failed: " + e.getMessage());
    }
  }

  /**
   * Indexes once, then re-indexes on every debounced batch of changed files until Ctrl-C. The watch
   * is registered before the first index, so a file changed during that index is not missed. The
   * index runs under one lock, so the first index and the batches never overlap.
   */
  private int watchLoop(Indexer indexer, Path cfg, Path captureDir) throws IOException {
    Object lock = new Object();
    SessionWatcher.Mode mode = poll ? SessionWatcher.Mode.POLLING : SessionWatcher.defaultMode();
    CountDownLatch stop = new CountDownLatch(1);
    Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
    try (SessionWatcher watcher =
        new SessionWatcher(
            cfg,
            mode,
            WATCH_DEBOUNCE,
            WATCH_POLL_INTERVAL,
            batch -> reindex(indexer, cfg, lock, batch))) {
      watcher.alsoWatch(captureDir).start();
      Indexer.Report first;
      synchronized (lock) {
        first = indexer.index(cfg, rebuild, System.out::println);
        printReport(first);
      }
      System.out.printf(
          "ccsa index: watching %s (%s); Ctrl-C to stop%n",
          cfg.resolve("projects"), mode.name().toLowerCase(Locale.ROOT));
      stop.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    System.out.println("ccsa index: stopped watching");
    return EXIT_OK;
  }

  /** Re-indexes after a batch of changed files; failures are reported and the watch goes on. */
  private static void reindex(Indexer indexer, Path cfg, Object lock, SessionWatcher.Batch batch) {
    synchronized (lock) {
      System.out.printf(
          "ccsa index: %d changed file(s)%s; re-indexing%n",
          batch.files().size(), batch.fullRescan() ? " (events lost: full rescan)" : "");
      try {
        printReport(indexer.index(cfg, false, System.out::println));
      } catch (IOException | RuntimeException e) {
        System.err.println("ccsa index: " + e);
      }
    }
  }

  private static void printReport(Indexer.Report r) {
    System.out.printf(
        "ccsa index: %d sessions found, %d indexed, %d unchanged, %d failed;"
            + " %d files, %d entries, %d skipped lines, %d drift findings, %d ms (run %d)%n",
        r.sessionsFound(),
        r.sessionsIndexed(),
        r.sessionsUnchanged(),
        r.sessionsFailed(),
        r.files(),
        r.entries(),
        r.skippedLines(),
        r.driftCount(),
        r.durationMs(),
        r.runId());
    for (String error : r.errors()) {
      System.err.println("ccsa index: " + error);
    }
  }
}
