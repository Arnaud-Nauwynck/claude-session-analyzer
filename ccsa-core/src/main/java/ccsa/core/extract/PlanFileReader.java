package ccsa.core.extract;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Reads the {@code plans/*.md} files of the Claude config dir into {@link PlanFile}s (E11). */
public final class PlanFileReader {

  /** The directory name under the Claude config dir. */
  public static final String PLANS_DIR = "plans";

  private PlanFileReader() {}

  /**
   * The plan files of the given Claude config dir, sorted by file name. Empty when the {@code
   * plans/} directory does not exist. A file that Claude Code deletes while it is being read is
   * skipped; bytes that are not UTF-8 are replaced.
   *
   * @throws IOException when the directory or a plan file cannot be read
   */
  public static List<PlanFile> read(Path claudeConfigDir) throws IOException {
    Path dir = claudeConfigDir.toAbsolutePath().normalize().resolve(PLANS_DIR);
    if (!Files.isDirectory(dir)) {
      return List.of();
    }
    List<Path> files;
    try (Stream<Path> s = Files.list(dir)) {
      files =
          s.filter(f -> f.getFileName().toString().endsWith(".md") && Files.isRegularFile(f))
              .sorted()
              .toList();
    }
    List<PlanFile> out = new ArrayList<>();
    for (Path file : files) {
      try {
        out.add(
            new PlanFile(
                file.toString(),
                Files.getLastModifiedTime(file).toInstant(),
                new String(Files.readAllBytes(file), StandardCharsets.UTF_8)));
      } catch (NoSuchFileException e) {
        // deleted since the listing
      }
    }
    return out;
  }
}
