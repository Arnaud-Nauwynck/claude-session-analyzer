package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SessionWatcherTest {

  private static final Duration DEBOUNCE = Duration.ofMillis(300);
  private static final Duration POLL = Duration.ofMillis(100);
  private static final long WAIT_MILLIS = 5_000;

  @TempDir Path cfg;

  private final List<SessionWatcher.Batch> batches = new ArrayList<>();

  private SessionWatcher start(SessionWatcher.Mode mode) throws IOException {
    SessionWatcher w =
        new SessionWatcher(
            cfg,
            mode,
            DEBOUNCE,
            POLL,
            b -> {
              synchronized (batches) {
                batches.add(b);
              }
            });
    w.start();
    return w;
  }

  private int batchCount() {
    synchronized (batches) {
      return batches.size();
    }
  }

  private boolean reported(Path file) {
    synchronized (batches) {
      return batches.stream().anyMatch(b -> b.files().contains(file.toAbsolutePath()));
    }
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + WAIT_MILLIS * 1_000_000L;
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("condition not met within " + WAIT_MILLIS + " ms");
      }
      Thread.sleep(20);
    }
  }

  private Path session(String project, String id) throws IOException {
    Path dir = cfg.resolve("projects").resolve(project);
    Files.createDirectories(dir);
    Path file = dir.resolve(id + ".jsonl");
    Files.writeString(file, "{\"type\":\"user\"}\n");
    return file;
  }

  @ParameterizedTest
  @EnumSource(SessionWatcher.Mode.class)
  void appendIsReportedAfterTheDebounce(SessionWatcher.Mode mode) throws Exception {
    Path file = session("-work-demo", "s1");
    try (SessionWatcher w = start(mode)) {
      Files.writeString(file, "{\"type\":\"user\"}\n", StandardOpenOption.APPEND);

      await(() -> reported(file));
      assertThat(batchCount()).isPositive();
    }
  }

  @ParameterizedTest
  @EnumSource(SessionWatcher.Mode.class)
  void burstOfAppendsIsCoalescedIntoFewBatches(SessionWatcher.Mode mode) throws Exception {
    Path file = session("-work-demo", "s1");
    try (SessionWatcher w = start(mode)) {
      for (int i = 0; i < 100; i++) {
        Files.writeString(file, "{\"type\":\"user\",\"i\":" + i + "}\n", StandardOpenOption.APPEND);
      }

      await(() -> reported(file));
      Thread.sleep(DEBOUNCE.toMillis() * 3); // let any trailing events arrive
      assertThat(batchCount()).isBetween(1, 5);
    }
  }

  @ParameterizedTest
  @EnumSource(SessionWatcher.Mode.class)
  void newSessionInNewProjectAndSubagentDirIsReported(SessionWatcher.Mode mode) throws Exception {
    Files.createDirectories(cfg.resolve("projects"));
    try (SessionWatcher w = start(mode)) {
      Path file = session("-new-project", "s2");
      Path sub = cfg.resolve("projects/-new-project/s2/subagents");
      Files.createDirectories(sub);
      Path agent = sub.resolve("agent-a1.jsonl");
      Files.writeString(agent, "{\"type\":\"user\"}\n");

      await(() -> reported(file) && reported(agent));
    }
  }

  @ParameterizedTest
  @EnumSource(SessionWatcher.Mode.class)
  void nonSessionFilesAreIgnored(SessionWatcher.Mode mode) throws Exception {
    Path file = session("-work-demo", "s1");
    try (SessionWatcher w = start(mode)) {
      Path notes = cfg.resolve("projects/-work-demo/notes.txt");
      Files.writeString(notes, "not a session");
      Files.writeString(file, "{\"type\":\"user\"}\n", StandardOpenOption.APPEND);

      await(() -> reported(file));
      assertThat(reported(notes)).isFalse();
    }
  }

  @Test
  void deletedSessionFileIsReportedInNativeMode() throws Exception {
    Path file = session("-work-demo", "s1");
    try (SessionWatcher w = start(SessionWatcher.Mode.NATIVE)) {
      Files.delete(file);

      await(() -> reported(file));
    }
  }

  @Test
  void closeIsIdempotentAndStopsReporting() throws Exception {
    Path file = session("-work-demo", "s1");
    SessionWatcher w = start(SessionWatcher.Mode.POLLING);
    w.close();
    w.close();
    Files.writeString(file, "{\"type\":\"user\"}\n", StandardOpenOption.APPEND);
    Thread.sleep(DEBOUNCE.toMillis() * 3);

    assertThat(reported(file)).isFalse();
  }

  @Test
  void watchLimitSwitchesToPolling() throws Exception {
    Path file = session("-work-demo", "s1");
    SessionWatcher w =
        new SessionWatcher(
            cfg,
            SessionWatcher.Mode.NATIVE,
            DEBOUNCE,
            POLL,
            b -> {
              synchronized (batches) {
                batches.add(b);
              }
            });
    w.registrar =
        (dir, service) -> {
          throw new IOException("User limit of inotify watches reached");
        };
    try (w) {
      w.start();
      await(() -> batchCount() > 0);
      Files.writeString(file, "{\"type\":\"user\"}\n", StandardOpenOption.APPEND);

      await(() -> reported(file));
    }
  }

  @Test
  void failingOverflowBatchDoesNotStopTheWatcher() throws Exception {
    Path file = session("-work-demo", "s1");
    SessionWatcher w =
        new SessionWatcher(
            cfg,
            SessionWatcher.Mode.NATIVE,
            DEBOUNCE,
            POLL,
            b -> {
              synchronized (batches) {
                batches.add(b);
              }
              if (b.fullRescan()) {
                throw new IllegalStateException("boom");
              }
            });
    java.util.concurrent.atomic.AtomicBoolean first =
        new java.util.concurrent.atomic.AtomicBoolean(true);
    SessionWatcher.Registrar real = w.registrar;
    w.registrar =
        (dir, service) -> {
          if (dir.endsWith("-other") && first.getAndSet(false)) {
            throw new java.nio.file.NoSuchFileException(dir.toString());
          }
          return real.register(dir, service);
        };
    session("-other", "s9");
    try (w) {
      w.start();
      await(() -> batchCount() > 0);
      Files.writeString(file, "{\"type\":\"user\"}\n", StandardOpenOption.APPEND);

      await(() -> reported(file));
    }
  }

  @ParameterizedTest
  @EnumSource(SessionWatcher.Mode.class)
  void captureLogsAreReported(SessionWatcher.Mode mode) throws Exception {
    Path capture = Files.createDirectories(cfg.resolve("home/capture"));
    SessionWatcher w =
        new SessionWatcher(
                cfg,
                mode,
                DEBOUNCE,
                POLL,
                b -> {
                  synchronized (batches) {
                    batches.add(b);
                  }
                })
            .alsoWatch(capture);
    try (w) {
      w.start();
      Path log = capture.resolve("s1.jsonl");
      Files.writeString(log, "{}\n");

      await(() -> reported(log));
    }
  }

  @Test
  void batchFilesAreImmutable() {
    SessionWatcher.Batch b = new SessionWatcher.Batch(Set.of(cfg), false);
    assertThat(b.files()).containsExactly(cfg);
  }

  @Test
  void defaultModeIsNativeExceptOnMac() {
    String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
    SessionWatcher.Mode expected =
        os.startsWith("mac") ? SessionWatcher.Mode.POLLING : SessionWatcher.Mode.NATIVE;
    assertThat(SessionWatcher.defaultMode()).isEqualTo(expected);
  }
}
