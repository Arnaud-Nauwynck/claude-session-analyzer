package ccsa.server.jobs;

import ccsa.store.Database;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Runs background jobs (re-index, re-match, ...) on virtual threads. Job state and progress are
 * persisted in the {@code job} table, written through the database's single writer. Progress
 * changes are pushed to SSE subscribers ({@link #subscribe}).
 */
@Service
public class JobService {

  private static final Logger LOG = LoggerFactory.getLogger(JobService.class);

  /** The work of one job. Reports progress through the context; throwing fails the job. */
  @FunctionalInterface
  public interface Work {
    void run(Progress progress) throws Exception;
  }

  /** Progress reporting handed to a running job. */
  @FunctionalInterface
  public interface Progress {
    /** Records {@code done} of {@code total} units finished. */
    void update(long done, long total);
  }

  private static final String SELECT =
      "SELECT id, kind, state, progress, total, started, finished, error FROM job WHERE id = ?";

  private final Database db;
  private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
  private final Map<Long, List<SseEmitter>> subscribers = new ConcurrentHashMap<>();
  private final Set<Long> active = ConcurrentHashMap.newKeySet();
  private final Counter started;
  private final Counter succeeded;
  private final Counter failed;

  public JobService(Database db, MeterRegistry meters) {
    this.db = db;
    this.started = meters.counter("ccsa.jobs.started");
    this.succeeded = meters.counter("ccsa.jobs.succeeded");
    this.failed = meters.counter("ccsa.jobs.failed");
    failInterrupted();
  }

  /** Jobs a previous process left unfinished will never finish: nothing is running them. */
  private void failInterrupted() {
    int rows =
        db.write(
            () -> {
              try (Connection c = db.dataSource().getConnection();
                  PreparedStatement ps =
                      c.prepareStatement(
                          "UPDATE job SET state = ?, finished = ?, error = ?"
                              + " WHERE state IN (?, ?)")) {
                ps.setString(1, JobState.FAILED.name());
                ps.setTimestamp(2, Timestamp.from(Instant.now()));
                ps.setString(3, "interrupted: the server stopped before the job finished");
                ps.setString(4, JobState.QUEUED.name());
                ps.setString(5, JobState.RUNNING.name());
                return ps.executeUpdate();
              }
            });
    if (rows > 0) {
      LOG.info("marked {} interrupted job(s) as failed", rows);
    }
  }

  /** Starts a job of the given kind and returns its persisted state (QUEUED). */
  public Job submit(String kind, Work work) {
    long id = insert(kind);
    started.increment();
    Job job = find(id).orElseThrow();
    active.add(id);
    executor.execute(() -> execute(id, work));
    return job;
  }

  /** The jobs this server process is running or has queued, oldest first. */
  public List<Job> active() {
    return active.stream()
        .sorted()
        .map(this::find)
        .flatMap(Optional::stream)
        .filter(job -> !job.isTerminal())
        .toList();
  }

  /** The persisted job, or empty when there is none with that id. */
  public Optional<Job> find(long id) {
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement(SELECT)) {
      ps.setLong(1, id);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() ? Optional.of(read(rs)) : Optional.empty();
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read job " + id, e);
    }
  }

  /**
   * An SSE stream of the job's state: the current state at once, then one {@code job} event per
   * change, completing when the job finishes. A finished job yields its state and completes.
   */
  public SseEmitter subscribe(long id) {
    SseEmitter emitter = new SseEmitter(0L);
    synchronized (this) {
      Job current = find(id).orElse(null);
      if (current == null) {
        emitter.completeWithError(new IllegalArgumentException("no job " + id));
        return emitter;
      }
      send(emitter, current);
      if (current.isTerminal()) {
        emitter.complete();
      } else {
        subscribers.computeIfAbsent(id, k -> new ArrayList<>()).add(emitter);
        emitter.onCompletion(() -> remove(id, emitter));
        emitter.onTimeout(() -> remove(id, emitter));
        emitter.onError(e -> remove(id, emitter));
      }
    }
    return emitter;
  }

  private void execute(long id, Work work) {
    update(id, JobState.RUNNING, 0, 0, null);
    Progress progress = (done, total) -> update(id, JobState.RUNNING, done, total, null);
    try {
      work.run(progress);
      update(id, JobState.SUCCEEDED, -1, -1, null);
      succeeded.increment();
    } catch (Throwable e) {
      // Errors too (out of memory, stack overflow): the job must not stay RUNNING.
      LOG.warn("job {} failed", id, e);
      update(id, JobState.FAILED, -1, -1, String.valueOf(e));
      failed.increment();
    } finally {
      active.remove(id);
    }
  }

  /** Persists a state change and publishes it. A negative progress or total keeps the old value. */
  private synchronized void update(long id, JobState state, long done, long total, String error) {
    Job before = find(id).orElseThrow();
    Instant finished = state.isTerminal() ? Instant.now() : null;
    long progress = done < 0 ? before.progress() : done;
    long totalUnits = total < 0 ? before.total() : total;
    db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection();
              PreparedStatement ps =
                  c.prepareStatement(
                      "UPDATE job SET state = ?, progress = ?, total = ?, finished = ?, error = ?"
                          + " WHERE id = ?")) {
            ps.setString(1, state.name());
            ps.setLong(2, progress);
            ps.setLong(3, totalUnits);
            ps.setTimestamp(4, finished == null ? null : Timestamp.from(finished));
            ps.setString(5, error);
            ps.setLong(6, id);
            return ps.executeUpdate();
          }
        });
    Job after = find(id).orElseThrow();
    // A copy: a failing emitter removes itself.
    for (SseEmitter emitter : List.copyOf(subscribers.getOrDefault(id, List.of()))) {
      send(emitter, after);
      if (after.isTerminal()) {
        emitter.complete();
      }
    }
    if (after.isTerminal()) {
      subscribers.remove(id);
    }
  }

  private void remove(long id, SseEmitter emitter) {
    synchronized (this) {
      List<SseEmitter> list = subscribers.get(id);
      if (list != null) {
        list.remove(emitter);
        if (list.isEmpty()) {
          subscribers.remove(id);
        }
      }
    }
  }

  private static void send(SseEmitter emitter, Job job) {
    try {
      emitter.send(SseEmitter.event().name("job").id(String.valueOf(job.id())).data(job));
    } catch (IOException | IllegalStateException e) {
      // The client went away, or the emitter is already completed; the job goes on.
      emitter.completeWithError(e);
    }
  }

  private long insert(String kind) {
    Instant now = Instant.now();
    return db.write(
        () -> {
          try (Connection c = db.dataSource().getConnection();
              PreparedStatement ps =
                  c.prepareStatement(
                      "INSERT INTO job (kind, state, progress, total, started) VALUES (?, ?, 0, 0, ?)",
                      Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, kind);
            ps.setString(2, JobState.QUEUED.name());
            ps.setTimestamp(3, Timestamp.from(now));
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
              keys.next();
              return keys.getLong(1);
            }
          }
        });
  }

  private static Job read(ResultSet rs) throws SQLException {
    return new Job(
        rs.getLong("id"),
        rs.getString("kind"),
        JobState.valueOf(rs.getString("state")),
        rs.getLong("progress"),
        rs.getLong("total"),
        toInstant(rs.getTimestamp("started")),
        toInstant(rs.getTimestamp("finished")),
        rs.getString("error"));
  }

  private static Instant toInstant(Timestamp ts) {
    return ts == null ? null : ts.toInstant();
  }
}
