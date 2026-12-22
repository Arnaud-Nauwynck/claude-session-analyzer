package ccsa.cli;

import ccsa.store.Database;
import ccsa.store.SessionQuery;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * {@code ccsa sessions}: lists the indexed sessions, newest first, as a table.
 *
 * <p>Exit codes: 0 done; 1 database failure; 2 bad {@code --since} value (picocli also uses 2 for
 * usage errors).
 */
@Command(
    name = "sessions",
    mixinStandardHelpOptions = true,
    description =
        "List the indexed sessions, newest first. --since takes 30m, 12h, 7d, 2w or a date"
            + " (yyyy-MM-dd, UTC). Run 'ccsa index' first. Exit codes: 0 done, 1 failure, 2 bad"
            + " option.")
final class SessionsCommand implements Callable<Integer> {

  static final int EXIT_OK = 0;
  static final int EXIT_FAILURE = 1;
  static final int EXIT_USAGE = 2;

  private static final Pattern RELATIVE = Pattern.compile("(\\d+)([mhdw])");
  private static final DateTimeFormatter TS =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

  @Option(
      names = "--project",
      paramLabel = "NAME",
      description = "only sessions of this encoded project directory")
  String project;

  @Option(
      names = "--since",
      paramLabel = "WHEN",
      description = "only sessions started since: 30m, 12h, 7d, 2w, or yyyy-MM-dd (UTC)")
  String since;

  @Option(
      names = "--home",
      paramLabel = "DIR",
      description = "ccsa home holding db/ (default: $CCSA_HOME, else ~/.ccsa)")
  Path home;

  @Override
  public Integer call() {
    Instant sinceInstant;
    try {
      sinceInstant = since == null ? null : parseSince(since, Instant.now());
    } catch (IllegalArgumentException e) {
      System.err.println("ccsa sessions: " + e.getMessage());
      return EXIT_USAGE;
    }
    Path dir = home != null ? home : Database.defaultHome();
    try (Database db = Database.open(dir)) {
      List<SessionQuery.SessionRow> rows = SessionQuery.list(db, project, sinceInstant);
      System.out.println(table(rows));
      return EXIT_OK;
    } catch (SQLException e) {
      System.err.println("ccsa sessions: " + e.getMessage());
      return EXIT_FAILURE;
    }
  }

  /**
   * The instant a {@code --since} value stands for: a relative duration back from {@code now}, or
   * the start of a UTC date.
   *
   * @throws IllegalArgumentException when the value is neither
   */
  static Instant parseSince(String value, Instant now) {
    Matcher m = RELATIVE.matcher(value.trim());
    if (m.matches()) {
      long n = Long.parseLong(m.group(1));
      Duration unit =
          switch (m.group(2)) {
            case "m" -> Duration.ofMinutes(1);
            case "h" -> Duration.ofHours(1);
            case "d" -> Duration.ofDays(1);
            default -> Duration.ofDays(7);
          };
      return now.minus(unit.multipliedBy(n));
    }
    try {
      return LocalDate.parse(value.trim()).atStartOfDay(ZoneOffset.UTC).toInstant();
    } catch (RuntimeException e) {
      throw new IllegalArgumentException(
          "--since must be like 30m, 12h, 7d, 2w or yyyy-MM-dd: " + value);
    }
  }

  static String table(List<SessionQuery.SessionRow> rows) {
    StringBuilder sb = new StringBuilder();
    sb.append(
        String.format(
            "%-38s %-28s %-16s %6s  %s%n", "SESSION", "PROJECT", "STARTED", "TURNS", "TITLE"));
    for (SessionQuery.SessionRow r : rows) {
      sb.append(
          String.format(
              "%-38s %-28s %-16s %6d  %s",
              r.id(),
              clip(r.project(), 28),
              r.start() == null ? "-" : TS.format(r.start()),
              r.turns(),
              r.title() == null ? "" : r.title()));
      sb.append(System.lineSeparator());
    }
    sb.append(rows.size()).append(" session(s)");
    return sb.toString();
  }

  private static String clip(String s, int max) {
    if (s == null) {
      return "";
    }
    return s.length() <= max ? s : s.substring(0, max - 1) + "…";
  }
}
