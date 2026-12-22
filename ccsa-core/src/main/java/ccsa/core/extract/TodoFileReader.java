package ccsa.core.extract;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the {@code todos/} directory of the Claude config dir into {@link TodoFile}s for the E09
 * cross-check. Files whose name is not {@code <sessionId>-agent-<agentId>.json} are skipped.
 *
 * <p>Claude Code names the todo file of the main agent with the session id as agent id; the
 * transcript records the main agent with a null agent id, so that case maps to a null {@link
 * TodoFile#agentId()}.
 */
public final class TodoFileReader {

  /** The directory name under the Claude config dir. */
  public static final String TODOS_DIR = "todos";

  private static final Pattern NAME = Pattern.compile("(.+?)-agent-(.+)\\.json");

  private TodoFileReader() {}

  /**
   * The todo files of the given Claude config dir, sorted by file name. Empty when the {@code
   * todos/} directory does not exist.
   *
   * @throws IOException when the directory or a matching file cannot be read
   */
  public static List<TodoFile> read(Path claudeConfigDir) throws IOException {
    Path dir = claudeConfigDir.resolve(TODOS_DIR);
    if (!Files.isDirectory(dir)) {
      return List.of();
    }
    List<Path> files;
    try (Stream<Path> s = Files.list(dir)) {
      files = s.filter(Files::isRegularFile).sorted().toList();
    }
    List<TodoFile> out = new ArrayList<>();
    for (Path file : files) {
      TodoFile todo = parse(file);
      if (todo != null) {
        out.add(todo);
      }
    }
    return out;
  }

  /** The todo file for one path, or null when its name does not match the expected pattern. */
  static TodoFile parse(Path file) throws IOException {
    Matcher m = NAME.matcher(file.getFileName().toString());
    if (!m.matches()) {
      return null;
    }
    String sessionId = m.group(1);
    String agent = m.group(2);
    String agentId = agent.equals(sessionId) ? null : agent;
    return new TodoFile(
        file.toAbsolutePath().toString(),
        sessionId,
        agentId,
        Files.getLastModifiedTime(file).toInstant(),
        Files.readString(file, StandardCharsets.UTF_8));
  }
}
