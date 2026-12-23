package ccsa.core.secondary;

import ccsa.core.parse.SessionFileParser;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The backups Claude Code takes of the files it edits: {@code file-history/<sessionId>/}. The
 * session JSONL names them, in {@code file-history-snapshot} and {@code file-history-delta}
 * entries.
 */
public final class FileHistoryReader {

  /**
   * The state of a file when a backup was taken.
   *
   * @param version the backup version, from 1
   * @param backupTime when it was taken, may be null
   * @param existed false when there was no file at that time
   * @param content the content; null when the file did not exist or its backup cannot be shown
   */
  public record Version(int version, Instant backupTime, boolean existed, String content) {}

  private record Backup(int version, Instant time, String fileName) {}

  private FileHistoryReader() {}

  /**
   * The backups of one file in one session, oldest first.
   *
   * @param jsonlFiles the JSONL files of the session
   * @param cwd the working directory of the session, against which relative names are resolved; may
   *     be null
   * @param absPaths the absolute names under which the file is known
   */
  public static List<Version> read(
      Path configDir,
      String sessionId,
      Collection<Path> jsonlFiles,
      String cwd,
      Set<String> absPaths)
      throws IOException {
    if (!TextFiles.isPlainName(sessionId)) {
      return List.of();
    }
    // Keyed by backup: later snapshots repeat the backups of earlier ones.
    Map<String, Backup> backups = new LinkedHashMap<>();
    for (Path jsonl : jsonlFiles) {
      SessionFileParser.parse(
          jsonl,
          entry -> {
            String type = entry.header().type();
            if ("file-history-snapshot".equals(type)) {
              entry
                  .raw()
                  .path("snapshot")
                  .path("trackedFileBackups")
                  .properties()
                  .forEach(e -> add(backups, e.getKey(), e.getValue(), cwd, absPaths));
            } else if ("file-history-delta".equals(type)) {
              add(
                  backups,
                  entry.raw().path("trackingPath").asText(""),
                  entry.raw().path("backup"),
                  cwd,
                  absPaths);
            }
          });
    }
    Path dir = configDir.resolve("file-history").resolve(sessionId);
    List<Version> out = new ArrayList<>();
    for (Backup b :
        backups.values().stream().sorted(Comparator.comparingInt(Backup::version)).toList()) {
      // A backup without a file name records that the file did not exist.
      boolean existed = b.fileName() != null;
      String content =
          existed && TextFiles.isPlainName(b.fileName())
              ? TextFiles.read(dir.resolve(b.fileName()))
              : null;
      out.add(new Version(b.version(), b.time(), existed, content));
    }
    return out;
  }

  /** The current content of the file, or null when it is gone or cannot be shown. */
  public static String current(Set<String> absPaths) throws IOException {
    for (String path : absPaths.stream().sorted().toList()) {
      try {
        String content = TextFiles.read(Path.of(path));
        if (content != null) {
          return content;
        }
      } catch (InvalidPathException e) {
        // not a name of this file system
      }
    }
    return null;
  }

  private static void add(
      Map<String, Backup> backups, String name, JsonNode backup, String cwd, Set<String> absPaths) {
    if (name.isEmpty() || !backup.isObject() || !names(name, backup, cwd, absPaths)) {
      return;
    }
    int version = backup.path("version").asInt(0);
    String fileName = backup.path("backupFileName").asText(null);
    Instant time = null;
    try {
      time = Instant.parse(backup.path("backupTime").asText(""));
    } catch (DateTimeParseException e) {
      // a backup without a usable time is still listed
    }
    backups.putIfAbsent(
        fileName == null ? "@v" + version : fileName, new Backup(version, time, fileName));
  }

  private static boolean names(String name, JsonNode backup, String cwd, Set<String> absPaths) {
    try {
      Path path = Path.of(name);
      if (!path.isAbsolute() && cwd != null) {
        path = Path.of(cwd).resolve(path);
      }
      if (absPaths.contains(path.normalize().toString())) {
        return true;
      }
      String parent = backup.path("realParentDir").asText("");
      return !parent.isEmpty()
          && path.getFileName() != null
          && absPaths.contains(Path.of(parent).resolve(path.getFileName()).toString());
    } catch (InvalidPathException e) {
      return false;
    }
  }
}
