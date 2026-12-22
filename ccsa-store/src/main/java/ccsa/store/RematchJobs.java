package ccsa.store;

import ccsa.core.context.ExtractContext;
import ccsa.core.extract.FileRule;
import ccsa.core.pattern.PatternSet;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.LongConsumer;

/**
 * Background re-match jobs (E17/E18): runs {@link PatternStore#rematch} or {@link
 * FileRuleRematch#rematch} off the caller's thread and tracks it in the {@code job} table ({@code
 * kind} {@code REMATCH} or {@code FILE_REMATCH}), so progress can be polled.
 *
 * <p>States: {@code RUNNING}, then {@code DONE} or {@code FAILED} (with {@code error}). {@code
 * total} is the number of stored tool calls when the job starts; {@code progress} is the number
 * scanned.
 */
public final class RematchJobs {

  public static final String KIND = "REMATCH";
  public static final String FILE_KIND = "FILE_REMATCH";
  public static final String RUNNING = "RUNNING";
  public static final String DONE = "DONE";
  public static final String FAILED = "FAILED";

  private static final AtomicInteger THREAD_IDS = new AtomicInteger();

  /** Single daemon worker: re-matches run one at a time, in submission order. */
  private static final ExecutorService WORKER =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "ccsa-rematch-" + THREAD_IDS.incrementAndGet());
            t.setDaemon(true);
            return t;
          });

  /** A snapshot of one job row. */
  public record JobStatus(
      long id, String kind, String state, long progress, long total, String error) {

    public boolean finished() {
      return !RUNNING.equals(state);
    }
  }

  /** A started job: its id, and a future that completes with the re-match result. */
  public record Started<T>(long jobId, Future<T> result) {}

  private RematchJobs() {}

  /**
   * Starts a background re-match of ONE pattern (see {@link PatternStore#rematch}). Returns once
   * the job row is written; the work itself runs on the job worker thread.
   */
  public static Started<PatternStore.RematchStats> start(
      Database db, PatternSet full, String patternName) {
    return submit(db, KIND, progress -> PatternStore.rematch(db, full, patternName, progress));
  }

  /**
   * Starts a background re-detection of files after a file-rule change (see {@link
   * FileRuleRematch#rematch}).
   */
  public static Started<FileRuleRematch.Stats> startFileRules(
      Database db, ExtractContext ctx, Collection<FileRule> changed) {
    return submit(db, FILE_KIND, progress -> FileRuleRematch.rematch(db, ctx, changed, progress));
  }

  private static <T> Started<T> submit(Database db, String kind, Function<LongConsumer, T> work) {
    long jobId = db.write(() -> insertJob(db, kind));
    Future<T> result =
        WORKER.submit(
            () -> {
              try {
                T stats = work.apply(scanned -> updateProgress(db, jobId, scanned));
                db.write(() -> finishJob(db, jobId, DONE, null));
                return stats;
              } catch (RuntimeException | Error e) {
                db.write(() -> finishJob(db, jobId, FAILED, String.valueOf(e)));
                throw e;
              }
            });
    return new Started<>(jobId, result);
  }

  /** The job with the given id, if it exists. */
  public static Optional<JobStatus> status(Database db, long jobId) {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT id, kind, state, progress, total, error FROM job WHERE id = ?")) {
      ps.setLong(1, jobId);
      try (ResultSet rs = ps.executeQuery()) {
        if (!rs.next()) {
          return Optional.empty();
        }
        return Optional.of(
            new JobStatus(
                rs.getLong(1),
                rs.getString(2),
                rs.getString(3),
                rs.getLong(4),
                rs.getLong(5),
                rs.getString(6)));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read job " + jobId, e);
    }
  }

  private static long insertJob(Database db, String kind) throws SQLException {
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement()) {
      long total;
      try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM tool_call")) {
        rs.next();
        total = rs.getLong(1);
      }
      try (PreparedStatement ps =
          c.prepareStatement(
              "INSERT INTO job (kind, state, progress, total, started) VALUES (?, ?, 0, ?, ?)",
              Statement.RETURN_GENERATED_KEYS)) {
        ps.setString(1, kind);
        ps.setString(2, RUNNING);
        ps.setLong(3, total);
        ps.setObject(4, now());
        ps.executeUpdate();
        try (ResultSet keys = ps.getGeneratedKeys()) {
          keys.next();
          return keys.getLong(1);
        }
      }
    }
  }

  private static Void updateProgress(Database db, long jobId, long scanned) {
    return db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection();
              PreparedStatement ps =
                  c.prepareStatement("UPDATE job SET progress = ? WHERE id = ?")) {
            ps.setLong(1, scanned);
            ps.setLong(2, jobId);
            ps.executeUpdate();
          }
          return null;
        });
  }

  private static Void finishJob(Database db, long jobId, String state, String error)
      throws SQLException {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement("UPDATE job SET state = ?, finished = ?, error = ? WHERE id = ?")) {
      ps.setString(1, state);
      ps.setObject(2, now());
      ps.setString(3, error);
      ps.setLong(4, jobId);
      ps.executeUpdate();
    }
    return null;
  }

  private static OffsetDateTime now() {
    return OffsetDateTime.now(ZoneOffset.UTC);
  }
}
