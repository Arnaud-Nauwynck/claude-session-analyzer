package ccsa.store;

import ccsa.store.grid.RegexFunctions;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/**
 * The embedded H2 database shared by the CLI and the server.
 *
 * <p>All processes use the same URL ({@link #jdbcUrl}). With {@code AUTO_SERVER=TRUE} the first
 * process that opens the file serves it to the others over loopback TCP, so the CLI and the server
 * can run at the same time. Each {@link Database} owns a HikariCP pool for reads and one dedicated
 * writer thread for ingest writes ({@link #write}); Flyway migrates the schema on open.
 *
 * <p>Maintenance: {@link #compact} runs {@code SHUTDOWN COMPACT} offline and refuses when another
 * process holds the file; {@link #backup} runs {@code BACKUP TO}.
 */
public final class Database implements AutoCloseable {

  /** HikariCP pool size per {@link Database}. */
  public static final int POOL_SIZE = 10;

  /** H2 {@code CACHE_SIZE} in KB: 256 MB by default. */
  public static final long DEFAULT_CACHE_SIZE_KB = 262_144L;

  /** H2 error code for "database may be already in use" (the file lock is held). */
  static final int H2_DATABASE_ALREADY_OPEN = 90020;

  static final String DB_NAME = "ccsa";
  static final String USER = "sa";
  static final String PASSWORD = "";

  private final Path home;
  private final HikariDataSource dataSource;
  private final ExecutorService writer;

  private Database(Path home, HikariDataSource dataSource) {
    this.home = home;
    this.dataSource = dataSource;
    this.writer =
        Executors.newSingleThreadExecutor(
            r -> {
              Thread t = new Thread(r, "ccsa-db-writer");
              t.setDaemon(true);
              return t;
            });
  }

  /**
   * The ccsa home directory: system property {@code ccsa.home}, else env {@code CCSA_HOME}, else
   * {@code ~/.ccsa}.
   */
  public static Path defaultHome() {
    String prop = System.getProperty("ccsa.home");
    if (prop != null && !prop.isBlank()) {
      return Path.of(prop);
    }
    String env = System.getenv("CCSA_HOME");
    if (env != null && !env.isBlank()) {
      return Path.of(env);
    }
    return Path.of(System.getProperty("user.home"), "." + ccsa.core.Ccsa.name());
  }

  /** H2 database base path (without the {@code .mv.db} suffix) under the given home. */
  public static Path dbBase(Path home) {
    return home.toAbsolutePath().normalize().resolve("db").resolve(DB_NAME);
  }

  /** The H2 file ({@code ccsa.mv.db}) under the given home. */
  public static Path dbFile(Path home) {
    return dbBase(home).resolveSibling(DB_NAME + ".mv.db");
  }

  /** The default backup file for a date: {@code <home>/backup/ccsa-<yyyy-MM-dd>.zip}. */
  public static Path defaultBackupFile(Path home, LocalDate date) {
    return home.toAbsolutePath().normalize().resolve("backup").resolve("ccsa-" + date + ".zip");
  }

  /**
   * The shared JDBC URL: {@code
   * jdbc:h2:file:<home>/db/ccsa;AUTO_SERVER=TRUE;WRITE_DELAY=0;CACHE_SIZE=<kb>}. Every process must
   * use this URL.
   *
   * <p>{@code WRITE_DELAY=0} writes each commit to the file before it returns. With the H2 default
   * (500 ms), killing the process shortly after a commit could leave a file holding only part of a
   * transaction: a {@code session_file} row without its session, so the session was never indexed
   * again, or a row lock that was never released.
   */
  public static String jdbcUrl(Path home, long cacheSizeKb) {
    return "jdbc:h2:file:"
        + checkedBase(home)
        + ";AUTO_SERVER=TRUE;WRITE_DELAY=0;CACHE_SIZE="
        + cacheSizeKb;
  }

  private static String checkedBase(Path home) {
    String base = dbBase(home).toString();
    if (base.indexOf(';') >= 0) {
      throw new IllegalArgumentException("ccsa home must not contain ';': " + base);
    }
    return base;
  }

  /** Opens the database under {@code home} with the default cache size, migrating the schema. */
  public static Database open(Path home) {
    return open(home, DEFAULT_CACHE_SIZE_KB);
  }

  /** Opens the database under {@code home}, creating it if needed, and migrates the schema. */
  public static Database open(Path home, long cacheSizeKb) {
    Path h = home.toAbsolutePath().normalize();
    try {
      Files.createDirectories(dbBase(h).getParent());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    HikariConfig config = new HikariConfig();
    config.setPoolName("ccsa-db");
    config.setJdbcUrl(jdbcUrl(h, cacheSizeKb));
    config.setUsername(USER);
    config.setPassword(PASSWORD);
    config.setMaximumPoolSize(POOL_SIZE);
    // Days, months and date filters are UTC days whatever the zone of the JVM, so the CLI, the
    // server and a container write and read the same statistics.
    config.setConnectionInitSql("SET TIME ZONE 'UTC'");
    HikariDataSource ds = new HikariDataSource(config);
    try {
      // The scripts are re-runnable, so a process killed mid-migration can migrate again.
      Migrations.migrate(ds);
      try (Connection c = ds.getConnection()) {
        RegexFunctions.register(c);
      }
    } catch (SQLException e) {
      ds.close();
      throw new IllegalStateException("cannot register the SQL functions", e);
    } catch (RuntimeException e) {
      ds.close();
      throw e;
    }
    return new Database(h, ds);
  }

  public Path home() {
    return home;
  }

  /** The pooled DataSource for reads (and for writes done inside {@link #write}). */
  public DataSource dataSource() {
    return dataSource;
  }

  /** Submits work to the single writer thread. Ingest writes go through here. */
  public <T> Future<T> submitWrite(Callable<T> work) {
    return writer.submit(work);
  }

  /** Runs work on the single writer thread and waits for its result. */
  public <T> T write(Callable<T> work) {
    try {
      return submitWrite(work).get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while waiting for a database write", e);
    } catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof RuntimeException re) {
        throw re;
      }
      throw new IllegalStateException("database write failed", cause);
    }
  }

  /** Work done on one connection inside a transaction. */
  @FunctionalInterface
  public interface SqlWork<T> {
    T apply(Connection c) throws SQLException;
  }

  /**
   * Runs {@code work} on the writer thread in one transaction: committed when it returns, rolled
   * back when it throws.
   */
  public <T> T inTransaction(SqlWork<T> work) {
    return write(
        () -> {
          try (Connection c = dataSource.getConnection()) {
            return transaction(c, work);
          }
        });
  }

  /** Runs {@code work} in one transaction of {@code c}, restoring its auto-commit mode after. */
  public static <T> T transaction(Connection c, SqlWork<T> work) throws SQLException {
    boolean autoCommit = c.getAutoCommit();
    c.setAutoCommit(false);
    try {
      T result = work.apply(c);
      c.commit();
      return result;
    } catch (Throwable e) {
      c.rollback();
      throw e;
    } finally {
      c.setAutoCommit(autoCommit);
    }
  }

  /**
   * Writes a consistent backup of the open database to {@code zip} ({@code BACKUP TO}). Parent
   * directories are created; an existing file is replaced by H2.
   */
  public Path backup(Path zip) throws SQLException, IOException {
    Path abs = zip.toAbsolutePath().normalize();
    Path parent = abs.getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    String sql = "BACKUP TO '" + abs.toString().replace("'", "''") + "'";
    try (Connection c = dataSource.getConnection();
        Statement st = c.createStatement()) {
      st.execute(sql);
    }
    return abs;
  }

  /** Thrown by {@link #compact} when another process holds the database file. */
  public static final class DatabaseInUseException extends Exception {
    private static final long serialVersionUID = 1L;

    DatabaseInUseException(Path file, SQLException cause) {
      super(
          "database is in use by another process (stop the server or the other ccsa): " + file,
          cause);
    }
  }

  /**
   * Offline compaction: opens the file without {@code AUTO_SERVER} and runs {@code SHUTDOWN
   * COMPACT}. Refuses with {@link DatabaseInUseException} when another process holds the file.
   *
   * @return false when there is no database file under {@code home} (nothing to do), else true
   */
  public static boolean compact(Path home) throws SQLException, DatabaseInUseException {
    Path file = dbFile(home);
    if (!Files.exists(file)) {
      return false;
    }
    String url = "jdbc:h2:file:" + checkedBase(home);
    try (Connection c = DriverManager.getConnection(url, USER, PASSWORD);
        Statement st = c.createStatement()) {
      st.execute("SHUTDOWN COMPACT");
    } catch (SQLException e) {
      if (e.getErrorCode() == H2_DATABASE_ALREADY_OPEN) {
        throw new DatabaseInUseException(file, e);
      }
      throw e;
    }
    return true;
  }

  /** Drains queued writes, then closes the pool. */
  @Override
  public void close() {
    writer.shutdown();
    try {
      writer.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    dataSource.close();
  }
}
