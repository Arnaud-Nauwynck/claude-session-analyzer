package ccsa.store;

import ccsa.store.Indexer.SessionFiles;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Finds the source files of the sessions: {@code projects/<enc>/<sessionId>.jsonl} with {@code
 * projects/<enc>/<sessionId>/subagents/agent-<agentId>.jsonl} under the config directory, and the
 * archive copies of files that are gone. A session id found in several project directories (resumed
 * from another cwd or worktree) is ONE session: the first project in name order gives its project,
 * and the files of the others are further sources of it.
 */
final class SessionDiscovery {

  /** Suffix of the archive copies (see {@link Archive}). */
  private static final String ARCHIVE_SUFFIX = ".jsonl.zst";

  private static final String SUBAGENTS = "subagents";

  private SessionDiscovery() {}

  /** Lists the main files and their subagent files under {@code configDir/projects}. */
  static List<SessionFiles> discover(Path configDir) throws IOException {
    Path projects = configDir.resolve("projects");
    if (!Files.isDirectory(projects)) {
      return List.of();
    }
    Map<String, SessionFiles> bySession = new LinkedHashMap<>();
    for (Path projectDir : listSorted(projects, Files::isDirectory)) {
      String project = projectDir.getFileName().toString();
      for (Path main : listSorted(projectDir, SessionDiscovery::isJsonlFile)) {
        String sessionId = stripSuffix(main.getFileName().toString(), ".jsonl");
        Path subDir = projectDir.resolve(sessionId).resolve(SUBAGENTS);
        List<Path> subs =
            Files.isDirectory(subDir)
                ? listSorted(subDir, SessionDiscovery::isJsonlFile)
                : List.of();
        SessionFiles first = bySession.get(sessionId);
        if (first == null) {
          bySession.put(sessionId, new SessionFiles(sessionId, project, main, subs, Map.of()));
        } else {
          List<Path> others = new ArrayList<>(first.subagents());
          others.add(main);
          others.addAll(subs);
          bySession.put(
              sessionId,
              new SessionFiles(
                  sessionId, first.project(), first.main(), List.copyOf(others), Map.of()));
        }
      }
    }
    return new ArrayList<>(bySession.values());
  }

  /**
   * Adds the files that are gone from disk but still archived under {@code archive}. A session on
   * disk keeps its live files, and only the archived files it lacks are added. A session without
   * any live file is added when {@code wanted} accepts its id and its main archive exists.
   *
   * @param projectOf the project directory name of each indexed session id; the archive's own
   *     record is used for the others
   */
  static List<SessionFiles> withArchived(
      Path configDir,
      Archive archive,
      List<SessionFiles> live,
      Map<String, String> projectOf,
      Predicate<String> wanted)
      throws IOException {
    Map<String, SessionFiles> bySession = new LinkedHashMap<>();
    for (SessionFiles s : live) {
      bySession.put(s.sessionId(), s);
    }
    Path root = archive.root();
    if (!Files.isDirectory(root)) {
      return live;
    }
    for (SessionFiles s : live) {
      bySession.put(s.sessionId(), augment(configDir, root, s));
    }
    for (Path archivedMain : listSorted(root, SessionDiscovery::isArchiveFile)) {
      String sessionId = stripSuffix(archivedMain.getFileName().toString(), ARCHIVE_SUFFIX);
      if (bySession.containsKey(sessionId) || !wanted.test(sessionId)) {
        continue;
      }
      String project = projectOf.get(sessionId);
      if (project == null) {
        project = archive.projectOf(sessionId).orElse(Indexer.ARCHIVED_PROJECT);
      }
      Path liveMain = configDir.resolve("projects").resolve(project).resolve(sessionId + ".jsonl");
      Map<Path, Path> archives = new HashMap<>();
      archives.put(liveMain, archivedMain);
      bySession.put(
          sessionId,
          augment(
              configDir,
              root,
              new SessionFiles(sessionId, project, liveMain, List.of(), archives)));
    }
    return new ArrayList<>(bySession.values());
  }

  /** The session with its archived subagent files and further main files that are not on disk. */
  private static SessionFiles augment(Path configDir, Path root, SessionFiles s)
      throws IOException {
    Path sessionDir = root.resolve(s.sessionId());
    if (!Files.isDirectory(sessionDir)) {
      return s;
    }
    List<Path> files = new ArrayList<>(s.subagents());
    Map<Path, Path> archives = new HashMap<>(s.archives());
    Path projects = configDir.resolve("projects");
    addSubagents(
        sessionDir.resolve(SUBAGENTS),
        projects.resolve(s.project()).resolve(s.sessionId()),
        s,
        files,
        archives);
    Path copies = sessionDir.resolve(Archive.COPIES);
    if (Files.isDirectory(copies)) {
      for (Path projectCopies : listSorted(copies, Files::isDirectory)) {
        Path projectDir = projects.resolve(projectCopies.getFileName().toString());
        Path archivedMain = projectCopies.resolve(Archive.COPY_MAIN + ARCHIVE_SUFFIX);
        if (Files.isRegularFile(archivedMain)) {
          add(projectDir.resolve(s.sessionId() + ".jsonl"), archivedMain, s, files, archives);
        }
        addSubagents(
            projectCopies.resolve(SUBAGENTS),
            projectDir.resolve(s.sessionId()),
            s,
            files,
            archives);
      }
    }
    if (files.size() == s.subagents().size()) {
      return s;
    }
    files.sort(null);
    return new SessionFiles(s.sessionId(), s.project(), s.main(), List.copyOf(files), archives);
  }

  private static void addSubagents(
      Path archivedDir,
      Path liveSessionDir,
      SessionFiles s,
      List<Path> files,
      Map<Path, Path> archives)
      throws IOException {
    if (!Files.isDirectory(archivedDir)) {
      return;
    }
    for (Path archived : listSorted(archivedDir, SessionDiscovery::isArchiveFile)) {
      String agentId = stripSuffix(archived.getFileName().toString(), ARCHIVE_SUFFIX);
      Path live =
          liveSessionDir.resolve(SUBAGENTS).resolve(Indexer.AGENT_PREFIX + agentId + ".jsonl");
      add(live, archived, s, files, archives);
    }
  }

  private static void add(
      Path live, Path archived, SessionFiles s, List<Path> files, Map<Path, Path> archives) {
    if (!files.contains(live) && !live.equals(s.main()) && !Files.isRegularFile(live)) {
      files.add(live);
      archives.put(live, archived);
    }
  }

  /** The project directory of a main or subagent file path. */
  static String projectOfFile(Path file) {
    Path dir = file.getParent();
    if (dir != null && SUBAGENTS.equals(String.valueOf(dir.getFileName()))) {
      dir = dir.getParent() == null ? null : dir.getParent().getParent();
    }
    return dir == null || dir.getFileName() == null ? null : dir.getFileName().toString();
  }

  private static boolean isArchiveFile(Path p) {
    return Files.isRegularFile(p) && p.getFileName().toString().endsWith(ARCHIVE_SUFFIX);
  }

  private static boolean isJsonlFile(Path p) {
    return Files.isRegularFile(p) && p.getFileName().toString().endsWith(".jsonl");
  }

  private static String stripSuffix(String name, String suffix) {
    return name.substring(0, name.length() - suffix.length());
  }

  private static List<Path> listSorted(Path dir, Predicate<Path> keep) throws IOException {
    try (Stream<Path> s = Files.list(dir)) {
      return s.filter(keep).sorted().toList();
    }
  }
}
