package ccsa.cli;

import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Finds the sessions under a Claude config directory and assembles them. A session is the file
 * {@code projects/<project>/<sessionId>.jsonl} with its subagent files in {@code
 * projects/<project>/<sessionId>/subagents/}, the same files as the indexer reads.
 */
final class SessionLocator {

  private static final String JSONL = ".jsonl";

  /** A main session file and the project directory it lives in. */
  record Located(String id, String project, Path mainFile, Path projectDir) {}

  /**
   * A lookup that cannot pick one session. The exit code says why: 3 for no match, 2 for an
   * ambiguous prefix.
   */
  static final class LookupException extends Exception {
    private static final long serialVersionUID = 1L;
    private final int exitCode;

    LookupException(String message, int exitCode) {
      super(message);
      this.exitCode = exitCode;
    }

    int exitCode() {
      return exitCode;
    }
  }

  private SessionLocator() {}

  /** Every main session under {@code configDir/projects}, sorted by project then id. */
  static List<Located> list(Path configDir, String projectFilter) throws IOException {
    Path projects = configDir.resolve("projects");
    if (!Files.isDirectory(projects)) {
      return List.of();
    }
    List<Located> out = new ArrayList<>();
    try (Stream<Path> dirs = Files.list(projects)) {
      for (Path dir : dirs.filter(Files::isDirectory).sorted().toList()) {
        String project = dir.getFileName().toString();
        if (projectFilter != null && !projectFilter.equals(project)) {
          continue;
        }
        for (Path f : jsonlFiles(dir)) {
          String name = f.getFileName().toString();
          String id = name.substring(0, name.length() - JSONL.length());
          out.add(new Located(id, project, f, dir));
        }
      }
    }
    out.sort(Comparator.comparing(Located::id).thenComparing(Located::project));
    return out;
  }

  /**
   * The one session whose id starts with {@code prefix}. An exact id always wins over a longer id
   * that starts with it.
   *
   * @throws LookupException when no session or more than one session matches
   */
  static Located find(Path configDir, String prefix) throws IOException, LookupException {
    List<Located> all = list(configDir, null);
    List<Located> exact = all.stream().filter(l -> l.id().equals(prefix)).toList();
    if (exact.size() == 1) {
      return exact.get(0);
    }
    List<Located> hits = all.stream().filter(l -> l.id().startsWith(prefix)).toList();
    if (hits.isEmpty()) {
      throw new LookupException("no session matches '" + prefix + "'", 3);
    }
    if (hits.size() > 1) {
      throw new LookupException(
          "session prefix '" + prefix + "' is ambiguous: " + hits.size() + " sessions match", 2);
    }
    return hits.get(0);
  }

  /**
   * Reads and assembles one session. Files of other sessions must not be passed to the assembler:
   * it keeps every entry it is given. A resumed session needs no other file, because its own file
   * starts with copies of its predecessor's entries.
   */
  static Session load(Located l) throws IOException {
    List<SourceFile> files = new ArrayList<>();
    for (Path p : filesOf(l)) {
      files.add(SourceFile.read(p));
    }
    return SessionAssembler.assemble(l.id(), files);
  }

  /** The main file of the session, then its subagent files. */
  static List<Path> filesOf(Located l) throws IOException {
    List<Path> out = new ArrayList<>();
    out.add(l.mainFile());
    Path subagents = l.projectDir().resolve(l.id()).resolve("subagents");
    if (Files.isDirectory(subagents)) {
      out.addAll(jsonlFiles(subagents));
    }
    return out;
  }

  private static List<Path> jsonlFiles(Path dir) throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      return files
          .filter(f -> f.getFileName().toString().endsWith(JSONL) && Files.isRegularFile(f))
          .sorted()
          .toList();
    }
  }
}
