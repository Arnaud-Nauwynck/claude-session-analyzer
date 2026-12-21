package ccsa.core.pattern;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Finds and reads the user's pattern file, {@code .ccsa/patterns.yaml}, for the CLI and the server.
 *
 * <p>Reading is {@link PatternFiles#read}: a file that is not valid throws {@link
 * PatternFileException} with every problem, and an unreadable file throws {@link IOException}.
 * Callers show those errors to the user; this class does not print anything.
 */
public final class PatternFileLoader {

  /** The file's location relative to a directory that holds it. */
  public static final Path RELATIVE_PATH = Path.of(".ccsa", "patterns.yaml");

  private PatternFileLoader() {}

  /**
   * The nearest {@code .ccsa/patterns.yaml} at or above {@code start}, searched from the directory
   * itself up to the file system root. Empty when no directory on the way has one.
   */
  public static Optional<Path> discover(Path start) {
    for (Path dir = start.toAbsolutePath().normalize(); dir != null; dir = dir.getParent()) {
      Path candidate = dir.resolve(RELATIVE_PATH);
      if (Files.isRegularFile(candidate)) {
        return Optional.of(candidate);
      }
    }
    return Optional.empty();
  }

  /**
   * Reads and validates a pattern file.
   *
   * @throws IOException when the file cannot be read
   * @throws PatternFileException when the file is not a valid pattern file
   */
  public static PatternFile read(Path file) throws IOException {
    return PatternFiles.read(Files.readString(file, StandardCharsets.UTF_8));
  }
}
