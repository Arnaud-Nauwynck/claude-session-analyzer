package ccsa.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.store.Database;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DbCommandTest {

  @TempDir Path home;

  @Test
  void compactWithoutDatabaseSucceeds() {
    assertThat(Main.run("db", "compact", "--home", home.toString())).isZero();
    assertThat(Files.exists(Database.dbFile(home))).isFalse();
  }

  @Test
  void backupWithoutDatabaseFails() {
    assertThat(Main.run("db", "backup", "--home", home.toString())).isEqualTo(1);
  }

  @Test
  void backupWritesZipToDefaultLocation() throws Exception {
    try (Database db = Database.open(home)) {
      assertThat(db.home()).isNotNull();
    }
    assertThat(Main.run("db", "backup", "--home", home.toString())).isZero();
    Path zip = Database.defaultBackupFile(home, LocalDate.now());
    assertThat(Files.size(zip)).isPositive();
  }

  @Test
  void compactAfterCloseSucceeds() throws Exception {
    try (Database db = Database.open(home)) {
      assertThat(db.home()).isNotNull();
    }
    assertThat(Main.run("db", "compact", "--home", home.toString())).isZero();
  }
}
