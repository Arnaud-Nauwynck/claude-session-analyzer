package ccsa.store;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;

/**
 * The Flyway configuration of the ccsa schema, shared by {@link Database} and the migration tests.
 *
 * <p>Every script can run again after a process was killed during it: H2 auto-commits DDL, so the
 * schema can change before Flyway records the script as applied, and the next open runs the same
 * script on the changed schema. The scripts therefore use {@code IF [NOT] EXISTS}, {@code CREATE OR
 * REPLACE VIEW} and recompute their derived tables whole.
 */
final class Migrations {

  static final String LOCATION = "classpath:db/migration";

  private Migrations() {}

  /** Migrates the database behind {@code ds} up to the latest version. */
  static void migrate(DataSource ds) {
    load(Flyway.configure().dataSource(ds).locations(LOCATION)).migrate();
  }

  /** Migrates the database at {@code url} (user {@code sa}, no password) up to the latest. */
  static void migrate(String url) {
    load(Flyway.configure().dataSource(url, "sa", "").locations(LOCATION)).migrate();
  }

  /** Migrates the database at {@code url} (user {@code sa}, no password) up to {@code target}. */
  static void migrate(String url, String target) {
    load(Flyway.configure().dataSource(url, "sa", "").locations(LOCATION).target(target)).migrate();
  }

  private static Flyway load(FluentConfiguration config) {
    Flyway flyway = config.load();
    // Realigns the checksums of scripts that were edited after they were applied, and drops failed
    // history rows left by a killed migration.
    flyway.repair();
    return flyway;
  }
}
