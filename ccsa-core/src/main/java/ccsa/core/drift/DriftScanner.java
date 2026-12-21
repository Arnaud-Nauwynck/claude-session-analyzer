package ccsa.core.drift;

import ccsa.core.parse.ParseResult;
import ccsa.core.parse.SessionFileParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** Builds a {@link DriftReport} from every session file under a Claude config directory. */
public final class DriftScanner {

  private DriftScanner() {}

  /**
   * Parses every {@code projects/**}{@code /*.jsonl} file under {@code configDir}, in sorted path
   * order, including subagent files.
   *
   * @throws NoSuchFileException if there is no {@code projects} directory
   */
  public static DriftReport scan(Path configDir) throws IOException {
    Path projects = configDir.toAbsolutePath().normalize().resolve("projects");
    if (!Files.isDirectory(projects)) {
      throw new NoSuchFileException(projects.toString(), null, "no projects directory");
    }
    List<Path> files;
    try (Stream<Path> s = Files.walk(projects)) {
      files =
          s.filter(Files::isRegularFile)
              .filter(p -> p.getFileName().toString().endsWith(".jsonl"))
              .sorted()
              .toList();
    }
    DriftReport report = new DriftReport();
    for (Path f : files) {
      ParseResult r = SessionFileParser.parse(f, report::recordEntry);
      report.recordFile(r);
    }
    return report;
  }
}
