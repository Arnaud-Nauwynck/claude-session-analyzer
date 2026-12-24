package ccsa.store;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_DELETE;
import static java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
import static java.nio.file.StandardWatchEventKinds.OVERFLOW;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Watches the session files under {@code configDir/projects} and reports the {@code .jsonl} files
 * that changed (ingest pipeline, step 5).
 *
 * <p>Two modes:
 *
 * <ul>
 *   <li>{@link Mode#NATIVE}: a {@link WatchService} on the config directory and on every directory
 *       under {@code projects/}, including {@code <session>/subagents/}. Directories that appear
 *       later are registered as they appear, and their files are reported at once.
 *   <li>{@link Mode#POLLING}: every poll interval, the size and mtime of every session file are
 *       compared with the previous scan. This is the default on macOS (no native backend) and can
 *       be chosen anywhere.
 * </ul>
 *
 * <p>Events are debounced per file: a file is reported once it has been quiet for the debounce
 * time, or once it has been changing for {@link #MAX_WAIT} (so a session still being written is
 * reported as it grows). Changes of one batch are reported together in one {@link Batch}. A {@link
 * WatchService} overflow, which may lose events, is reported as a {@link Batch} with {@code
 * fullRescan} set.
 *
 * <p>The watcher never writes anything. {@link #start()} takes the initial state synchronously, so
 * changes made after it returns are seen. The callback runs on the watcher thread.
 */
public final class SessionWatcher implements AutoCloseable {

  /** How the file system is observed. */
  public enum Mode {
    /** {@link WatchService} (inotify on Linux, Windows backend, kqueue-based on BSD). */
    NATIVE,
    /** Size and mtime are compared every poll interval. */
    POLLING
  }

  /** Default quiet time of a file before it is reported. */
  public static final Duration DEFAULT_DEBOUNCE = Duration.ofSeconds(1);

  /** Default interval of the polling scan. */
  public static final Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(2);

  /** A file that keeps changing is reported at least this often. */
  static final Duration MAX_WAIT = Duration.ofSeconds(10);

  /** How often the native loop checks for debounced files when no event arrives. */
  private static final long NATIVE_TICK_MILLIS = 200;

  private static final String PROJECTS = "projects";
  private static final String JSONL = ".jsonl";

  /**
   * Files reported by one debounced batch.
   *
   * @param files the changed session files (absolute paths), sorted; empty for a full rescan
   * @param fullRescan true when events may have been lost; the whole tree must be re-read
   */
  public record Batch(Set<Path> files, boolean fullRescan) {

    public Batch {
      files = Set.copyOf(files);
    }
  }

  /** Size and mtime of a file, as seen by the polling scan. */
  private record Stamp(long size, long mtimeMillis) {}

  /** A pending file: first and last time it was reported as changed, in nanoTime. */
  private record Pending(long first, long last) {}

  /** Registers a directory with the watch service; replaced by tests. */
  interface Registrar {
    WatchKey register(Path dir, WatchService service) throws IOException;
  }

  private final Path configDir;
  private final Path projects;

  /** Falls back to {@link Mode#POLLING} when the native watches run out. */
  private Mode mode;

  Registrar registrar =
      (dir, watch) -> dir.register(watch, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE);

  /** The capture directory of ccsa-hook, watched besides the session files; may be null. */
  private Path captureDir;

  /** Why the native watches cannot cover the tree; null while they do. */
  private IOException watchFailure;

  private final long debounceNanos;
  private final long pollNanos;
  private final Consumer<Batch> onBatch;

  private final Map<Path, Pending> pending = new HashMap<>();
  private final Map<Path, Stamp> snapshot = new HashMap<>();
  private boolean overflow;
  private long nextPollAt;

  private WatchService service;
  private final Map<WatchKey, Path> dirs = new HashMap<>();

  private volatile boolean closed;
  private Thread thread;

  /**
   * @param configDir the Claude config directory (holds {@code projects/})
   * @param mode how to observe the file system
   * @param debounce quiet time before a changed file is reported (not negative)
   * @param pollInterval interval of the polling scan (only used in {@link Mode#POLLING})
   * @param onBatch receives each debounced batch on the watcher thread
   */
  public SessionWatcher(
      Path configDir,
      Mode mode,
      Duration debounce,
      Duration pollInterval,
      Consumer<Batch> onBatch) {
    this.configDir = Objects.requireNonNull(configDir, "configDir").toAbsolutePath();
    this.projects = this.configDir.resolve(PROJECTS);
    this.mode = Objects.requireNonNull(mode, "mode");
    this.debounceNanos = Objects.requireNonNull(debounce, "debounce").toNanos();
    this.pollNanos = Objects.requireNonNull(pollInterval, "pollInterval").toNanos();
    if (debounceNanos < 0 || pollNanos <= 0) {
      throw new IllegalArgumentException("debounce must be >= 0 and pollInterval > 0");
    }
    this.onBatch = Objects.requireNonNull(onBatch, "onBatch");
  }

  /**
   * The mode used when none is chosen: polling on macOS (no native backend), the native {@link
   * WatchService} elsewhere.
   */
  public static Mode defaultMode() {
    String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    return os.startsWith("mac") ? Mode.POLLING : Mode.NATIVE;
  }

  /**
   * Also reports the {@code .jsonl} files of the capture directory of ccsa-hook, so that the
   * changes a hook records are indexed without waiting for the transcript. Call before {@link
   * #start()}; the directory must exist.
   */
  public SessionWatcher alsoWatch(Path dir) {
    this.captureDir = dir.toAbsolutePath();
    return this;
  }

  /**
   * Registers the watches (native) or takes the first snapshot (polling), then starts the watcher
   * thread. Changes made after this method returns are reported.
   *
   * @throws IOException if the watch service cannot be created
   * @throws IllegalStateException if already started or closed
   */
  public synchronized void start() throws IOException {
    if (thread != null || closed) {
      throw new IllegalStateException("already started or closed");
    }
    if (mode == Mode.NATIVE) {
      service = FileSystems.getDefault().newWatchService();
      register(configDir);
      registerTree(projects);
      if (captureDir != null) {
        register(captureDir);
      }
      if (watchFailure != null) {
        fallBackToPolling();
      }
    } else {
      scan(false);
      nextPollAt = System.nanoTime() + pollNanos;
    }
    thread = new Thread(this::loop, "ccsa-session-watcher");
    thread.setDaemon(true);
    thread.start();
  }

  /** Stops the watcher thread and releases the watch service. Safe to call more than once. */
  @Override
  public void close() {
    closed = true;
    Thread t;
    WatchService s;
    synchronized (this) {
      t = thread;
      s = service;
    }
    if (s != null) {
      try {
        s.close();
      } catch (IOException e) {
        // Closing only stops the watch; nothing else depends on it.
      }
    }
    if (t != null && t != Thread.currentThread()) {
      t.interrupt();
      try {
        t.join(TimeUnit.SECONDS.toMillis(5));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private void loop() {
    try {
      while (!closed) {
        if (mode == Mode.NATIVE) {
          pollNative();
          if (watchFailure != null) {
            fallBackToPolling();
          }
        } else {
          long now = System.nanoTime();
          if (now >= nextPollAt) {
            scan(true);
            nextPollAt = System.nanoTime() + pollNanos;
          }
          Thread.sleep(NATIVE_TICK_MILLIS);
        }
        flush(System.nanoTime());
      }
    } catch (ClosedWatchServiceException | InterruptedException e) {
      // closed: the loop ends
    }
  }

  /** Waits for one tick of watch events and records the files they name. */
  private void pollNative() throws InterruptedException {
    WatchKey key = service.poll(NATIVE_TICK_MILLIS, TimeUnit.MILLISECONDS);
    if (key == null) {
      return;
    }
    Path dir = dirs.get(key);
    long now = System.nanoTime();
    for (WatchEvent<?> ev : key.pollEvents()) {
      if (ev.kind() == OVERFLOW) {
        overflow = true;
        continue;
      }
      if (dir == null) {
        continue;
      }
      Path child = dir.resolve((Path) ev.context());
      if (!child.startsWith(projects) && !dir.equals(captureDir)) {
        continue; // the config directory itself: only projects/ matters
      }
      if (ev.kind() == ENTRY_CREATE && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
        // A new project or session directory: its files may already exist, so report them too.
        registerTree(child);
        markTree(child, now);
      } else if (hasSessionName(child)) {
        // Created, modified or deleted: a deleted file is no longer a regular file.
        mark(child, now);
      }
    }
    if (!key.reset()) {
      dirs.remove(key);
    }
  }

  /** Registers one directory and, below {@code projects}, all its subdirectories. */
  private void registerTree(Path root) {
    if (!Files.isDirectory(root)) {
      return;
    }
    try {
      Files.walkFileTree(
          root,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
              register(d);
              return FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException e) {
      // A directory that vanished while walking is not watched; the next scan covers its files.
      overflow = true;
    }
  }

  private void register(Path dir) {
    try {
      dirs.put(registrar.register(dir, service), dir);
    } catch (NoSuchFileException e) {
      // vanished meanwhile: the rescan covers it
      overflow = true;
    } catch (IOException e) {
      // such as the inotify watch limit: later changes below this directory would be missed
      watchFailure = e;
      overflow = true;
    }
  }

  /** Replaces the native watches by polling, with a full rescan for what may have been missed. */
  private void fallBackToPolling() {
    System.err.println(
        "ccsa watch: cannot watch every directory ("
            + watchFailure.getMessage()
            + "); switching to polling");
    watchFailure = null;
    mode = Mode.POLLING;
    try {
      service.close();
    } catch (IOException e) {
      // nothing else depends on it
    }
    dirs.clear();
    scan(false);
    nextPollAt = System.nanoTime() + pollNanos;
    overflow = true;
  }

  /** Marks every session file under {@code dir} as changed (files that appeared unseen). */
  private void markTree(Path dir, long now) {
    for (Path f : sessionFilesUnder(dir)) {
      mark(f, now);
    }
  }

  /** Polling: compares the tree with the previous snapshot. */
  private void scan(boolean report) {
    Map<Path, Stamp> current = new HashMap<>();
    Set<Path> files = sessionFilesUnder(projects);
    if (captureDir != null) {
      files.addAll(sessionFilesUnder(captureDir));
    }
    for (Path f : files) {
      try {
        BasicFileAttributes a = Files.readAttributes(f, BasicFileAttributes.class);
        current.put(f, new Stamp(a.size(), a.lastModifiedTime().toMillis()));
      } catch (IOException e) {
        // Vanished between listing and stat: it shows up as deleted below.
      }
    }
    if (report) {
      long now = System.nanoTime();
      for (Map.Entry<Path, Stamp> e : current.entrySet()) {
        if (!e.getValue().equals(snapshot.get(e.getKey()))) {
          mark(e.getKey(), now);
        }
      }
      for (Path old : snapshot.keySet()) {
        if (!current.containsKey(old)) {
          mark(old, now);
        }
      }
    }
    snapshot.clear();
    snapshot.putAll(current);
  }

  /** The {@code .jsonl} files under {@code dir}, in sorted order; empty if unreadable. */
  private static Set<Path> sessionFilesUnder(Path dir) {
    Set<Path> out = new TreeSet<>();
    if (!Files.isDirectory(dir)) {
      return out;
    }
    try (Stream<Path> s = Files.walk(dir)) {
      s.filter(SessionWatcher::isSessionFile).forEach(out::add);
    } catch (IOException | UncheckedIOException e) {
      // A directory that disappears while walking: the files left are still reported.
    }
    return out;
  }

  private static boolean isSessionFile(Path p) {
    return hasSessionName(p) && Files.isRegularFile(p);
  }

  private static boolean hasSessionName(Path p) {
    return p.getFileName() != null && p.getFileName().toString().endsWith(JSONL);
  }

  private void mark(Path file, long now) {
    Pending p = pending.get(file);
    pending.put(file, p == null ? new Pending(now, now) : new Pending(p.first(), now));
  }

  /** Reports the files that are quiet for the debounce time, or changing for too long. */
  private void flush(long now) {
    if (overflow) {
      overflow = false;
      pending.clear();
      report(new Batch(Set.of(), true));
      return;
    }
    Set<Path> ready = new TreeSet<>();
    pending
        .entrySet()
        .removeIf(
            e -> {
              Pending p = e.getValue();
              boolean quiet = now - p.last() >= debounceNanos;
              boolean tooLong = now - p.first() >= MAX_WAIT.toNanos();
              if (quiet || tooLong) {
                ready.add(e.getKey());
                return true;
              }
              return false;
            });
    if (!ready.isEmpty()) {
      report(new Batch(ready, false));
    }
  }

  private void report(Batch batch) {
    try {
      onBatch.accept(batch);
    } catch (RuntimeException e) {
      // The callback reports its own failures; a bad batch must not stop the watcher.
      System.err.println("ccsa watch: " + e);
    }
  }
}
