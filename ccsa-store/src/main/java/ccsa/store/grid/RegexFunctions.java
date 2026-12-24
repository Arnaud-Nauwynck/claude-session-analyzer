package ccsa.store.grid;

import com.google.re2j.Pattern;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SQL functions backed by RE2/J. H2's own {@code REGEXP_LIKE} backtracks, and one slow evaluation
 * cannot be interrupted by a query timeout, so user regexes are evaluated here instead.
 */
public final class RegexFunctions {

  private static final int MAX_CACHED = 64;
  private static final int REGISTER_ATTEMPTS = 3;
  private static final Map<String, Pattern> CACHE = new ConcurrentHashMap<>();

  private RegexFunctions() {}

  /**
   * Declares the SQL functions in a database. This is not a migration script: the build runs those
   * to generate code before this class is compiled.
   *
   * <p>H2 does not check and add an alias atomically: when two connections declare it at once, one
   * can fail with "object already exists" despite {@code IF NOT EXISTS}. The other connection may
   * belong to another process, so the statement is retried rather than locked; the retry finds the
   * alias and does nothing.
   */
  public static void register(Connection connection) throws SQLException {
    try (Statement st = connection.createStatement()) {
      for (int attempt = 1; ; attempt++) {
        try {
          st.execute(
              "CREATE ALIAS IF NOT EXISTS CCSA_REGEXP DETERMINISTIC FOR"
                  + " 'ccsa.store.grid.RegexFunctions.find'");
          return;
        } catch (SQLException e) {
          if (attempt >= REGISTER_ATTEMPTS) {
            throw e;
          }
        }
      }
    }
  }

  /** The SQL function {@code CCSA_REGEXP(value, regex)}: whether the regex occurs in the value. */
  public static Boolean find(String value, String regex) {
    if (value == null || regex == null) {
      return null;
    }
    Pattern pattern = CACHE.get(regex);
    if (pattern == null) {
      pattern = Pattern.compile(regex);
      if (CACHE.size() >= MAX_CACHED) {
        CACHE.clear();
      }
      CACHE.put(regex, pattern);
    }
    return pattern.matcher(value).find();
  }
}
