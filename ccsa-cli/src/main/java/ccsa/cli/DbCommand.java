package ccsa.cli;

import ccsa.store.Database;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code ccsa db}: maintenance of the H2 index database.
 *
 * <p>Subcommands: {@code compact} (offline, {@code SHUTDOWN COMPACT}) and {@code backup} ({@code
 * BACKUP TO}). Exit codes: 0 success; 1 failure; 4 compact refused because another process (the
 * server or another ccsa) holds the database. Usage errors exit 2 (picocli).
 */
@Command(
    name = "db",
    mixinStandardHelpOptions = true,
    description = "Maintain the index database: compact (offline) and backup.",
    subcommands = {DbCommand.Compact.class, DbCommand.Backup.class})
final class DbCommand implements Callable<Integer> {

  static final int EXIT_OK = 0;
  static final int EXIT_FAILURE = 1;
  static final int EXIT_IN_USE = 4;

  @Override
  public Integer call() {
    CommandLine.usage(this, System.out);
    return EXIT_OK;
  }

  /** {@code ccsa db compact}: offline compaction after deletes. */
  @Command(
      name = "compact",
      mixinStandardHelpOptions = true,
      description =
          "Compact the database file (SHUTDOWN COMPACT). Refuses if another process holds it."
              + " Exit codes: 0 done (or no database), 1 failure, 4 in use.")
  static final class Compact implements Callable<Integer> {

    @Option(
        names = "--home",
        paramLabel = "DIR",
        description = "ccsa home holding db/ (default: $CCSA_HOME, else ~/.ccsa)")
    Path home;

    @Override
    public Integer call() {
      Path dir = home != null ? home : Database.defaultHome();
      try {
        if (!Database.compact(dir)) {
          System.out.println("ccsa db compact: no database under " + dir + ", nothing to do");
          return EXIT_OK;
        }
      } catch (Database.DatabaseInUseException e) {
        System.err.println("ccsa db compact: " + e.getMessage());
        return EXIT_IN_USE;
      } catch (SQLException e) {
        System.err.println("ccsa db compact: " + e.getMessage());
        return EXIT_FAILURE;
      }
      System.out.println("ccsa db compact: compacted " + Database.dbFile(dir));
      return EXIT_OK;
    }
  }

  /** {@code ccsa db backup}: writes a zip backup of the database. */
  @Command(
      name = "backup",
      mixinStandardHelpOptions = true,
      description =
          "Write a zip backup (BACKUP TO). Default file: <home>/backup/ccsa-<yyyy-MM-dd>.zip."
              + " Exit codes: 0 done, 1 failure.")
  static final class Backup implements Callable<Integer> {

    @Option(
        names = "--home",
        paramLabel = "DIR",
        description = "ccsa home holding db/ (default: $CCSA_HOME, else ~/.ccsa)")
    Path home;

    @Option(
        names = "--out",
        paramLabel = "FILE",
        description = "backup zip file (default: <home>/backup/ccsa-<yyyy-MM-dd>.zip)")
    Path out;

    @Override
    public Integer call() {
      Path dir = home != null ? home : Database.defaultHome();
      if (!Files.exists(Database.dbFile(dir))) {
        System.err.println("ccsa db backup: no database under " + dir);
        return EXIT_FAILURE;
      }
      Path target = out != null ? out : Database.defaultBackupFile(dir, LocalDate.now());
      try (Database db = Database.open(dir)) {
        Path written = db.backup(target);
        System.out.println("ccsa db backup: wrote " + written);
        return EXIT_OK;
      } catch (SQLException | IOException e) {
        System.err.println("ccsa db backup: " + e.getMessage());
        return EXIT_FAILURE;
      }
    }
  }
}
