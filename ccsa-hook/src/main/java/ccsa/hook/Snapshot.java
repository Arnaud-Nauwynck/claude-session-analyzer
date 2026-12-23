package ccsa.hook;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/**
 * The state of a working directory at one moment.
 *
 * @param git whether {@code root} is a git work tree
 * @param root the work tree root, or the working directory outside git
 * @param scope the watched directory relative to {@code root}, empty for all of it
 * @param head the commit of HEAD in git mode, else null
 * @param files by path relative to {@code root}: in git mode the content hash of each dirty path
 *     (null when the file is missing), outside git the size and mtime of every file
 * @param added the dirty paths new to git; not saved, only the later of two snapshots needs it
 * @param truncated whether the scan outside git stopped at its file limit
 */
record Snapshot(
    boolean git,
    Path root,
    String scope,
    String head,
    SortedMap<String, String> files,
    Set<String> added,
    boolean truncated) {

  static final int MAX_SCANNED_FILES = 20_000;
  private static final long MAX_HASHED_BYTES = 16L << 20;
  private static final int GIT_TIMEOUT_SECONDS = 20;
  private static final String NO_COMMIT = "(initial)";

  /** Which paths to leave out: the configured globs, and ccsa's own directory. */
  record Filter(List<PathMatcher> excludes, Path ccsaHome) {
    boolean accepts(Path root, String relative) {
      Path path = Path.of(relative);
      return !root.resolve(path).startsWith(ccsaHome)
          && excludes.stream().noneMatch(m -> m.matches(path));
    }
  }

  static Snapshot take(Path cwd, Filter filter, Path tmpDir) throws IOException {
    Path dir = cwd.toRealPath();
    for (Path p = dir; p != null; p = p.getParent()) {
      if (Files.exists(p.resolve(".git"))) {
        return takeGit(p, p.relativize(dir).toString(), filter, tmpDir);
      }
    }
    return scan(dir, filter);
  }

  /** A new snapshot of the same directory, wherever the command has moved to since. */
  Snapshot retake(Filter filter, Path tmpDir) throws IOException {
    return git ? takeGit(root, scope, filter, tmpDir) : scan(root, filter);
  }

  private static Snapshot takeGit(Path root, String scope, Filter filter, Path tmpDir)
      throws IOException {
    String out =
        git(
            root,
            tmpDir,
            scope,
            "status",
            "--porcelain=v2",
            "--branch",
            "--untracked-files=all",
            "--no-renames",
            "-z");
    String head = NO_COMMIT;
    SortedMap<String, String> files = new TreeMap<>();
    Set<String> added = new HashSet<>();
    Set<String> unstaged = new HashSet<>();
    for (String record : out.split("\0", -1)) {
      // the number of space separated fields before the path depends on the record type
      int fields = 0;
      if (record.startsWith("1 ")) {
        fields = 8;
      } else if (record.startsWith("u ")) {
        fields = 10;
      } else if (record.startsWith("? ")) {
        fields = 1;
      }
      if (record.startsWith("# branch.oid ")) {
        head = record.substring("# branch.oid ".length());
      } else if (fields > 0) {
        int start = 0;
        for (int i = 0; i < fields; i++) {
          start = record.indexOf(' ', start) + 1;
        }
        String path = record.substring(start);
        // a trailing slash is a nested repository
        if (!path.endsWith("/") && filter.accepts(root, path)) {
          files.put(path, hash(root.resolve(path)));
          // "git rm --cached" lists a path twice: deleted from the index, then untracked
          if (record.startsWith("1 D")) {
            unstaged.add(path);
          }
          boolean untracked = record.startsWith("? ") && !unstaged.contains(path);
          if (untracked || (fields == 8 && record.substring(2, 4).indexOf('A') >= 0)) {
            added.add(path);
          }
        }
      }
    }
    return new Snapshot(true, root, scope, head, files, added, false);
  }

  private static Snapshot scan(Path root, Filter filter) throws IOException {
    SortedMap<String, String> files = new TreeMap<>();
    boolean[] truncated = {false};
    Files.walkFileTree(
        root,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
            String name = String.valueOf(dir.getFileName());
            boolean skipped =
                !dir.equals(root)
                    && (name.equals(".git")
                        || name.equals("node_modules")
                        || !filter.accepts(root, root.relativize(dir).toString()));
            return skipped ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            String relative = root.relativize(file).toString();
            if (filter.accepts(root, relative)) {
              if (files.size() >= MAX_SCANNED_FILES) {
                truncated[0] = true;
                return FileVisitResult.TERMINATE;
              }
              files.put(relative, attrs.size() + ":" + attrs.lastModifiedTime().toInstant());
            }
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFileFailed(Path file, IOException e) {
            return FileVisitResult.CONTINUE;
          }
        });
    return new Snapshot(false, root, "", null, files, Set.of(), truncated[0]);
  }

  /** The paths changed between this snapshot and a later one, with what happened to each. */
  SortedMap<String, String> changesTo(Snapshot after, Filter filter, Path tmpDir)
      throws IOException {
    SortedMap<String, String> changes = new TreeMap<>();
    // clean before and after, but changed by a commit, checkout, pull, reset...
    Map<String, String> committed = git ? committedChanges(after.head, filter, tmpDir) : Map.of();
    TreeSet<String> paths = new TreeSet<>(files.keySet());
    paths.addAll(after.files.keySet());
    paths.addAll(committed.keySet());
    for (String path : paths) {
      String op;
      if (!git) {
        // a truncated scan cannot tell a missing path from one it did not reach
        boolean partial = truncated || after.truncated;
        boolean both = files.containsKey(path) && after.files.containsKey(path);
        op = partial && !both ? null : op(files.get(path), after.files.get(path));
      } else {
        String now =
            after.files.containsKey(path) ? after.files.get(path) : hash(root.resolve(path));
        if (files.containsKey(path)) {
          op = op(files.get(path), now);
        } else if (now == null) {
          op = "deleted";
        } else if (committed.containsKey(path)) {
          op = committed.get(path);
        } else {
          op = after.added.contains(path) ? "created" : "modified";
        }
      }
      if (op != null) {
        changes.put(path, op);
      }
    }
    return changes;
  }

  private static String op(String before, String after) {
    if (before == null) {
      return after == null ? null : "created";
    }
    if (after == null) {
      return "deleted";
    }
    return before.equals(after) ? null : "modified";
  }

  private Map<String, String> committedChanges(String newHead, Filter filter, Path tmpDir)
      throws IOException {
    Map<String, String> changes = new LinkedHashMap<>();
    if (head.equals(newHead) || newHead.equals(NO_COMMIT)) {
      return changes;
    }
    if (head.equals(NO_COMMIT)) {
      String out = git(root, tmpDir, scope, "ls-tree", "-r", "--name-only", "-z", newHead);
      for (String path : out.split("\0", -1)) {
        if (!path.isEmpty() && filter.accepts(root, path)) {
          changes.put(path, "created");
        }
      }
      return changes;
    }
    String out =
        git(root, tmpDir, scope, "diff", "--name-status", "--no-renames", "-z", head, newHead);
    String[] tokens = out.split("\0", -1);
    for (int i = 0; i + 1 < tokens.length; i += 2) {
      String path = tokens[i + 1];
      if (filter.accepts(root, path)) {
        String op =
            switch (tokens[i]) {
              case "A" -> "created";
              case "D" -> "deleted";
              default -> "modified";
            };
        changes.put(path, op);
      }
    }
    return changes;
  }

  /** Runs git in {@code root}, limited to {@code path} (empty for everything). */
  private static String git(Path root, Path tmpDir, String path, String... args)
      throws IOException {
    // no optional locks: never make a concurrent git command of the session fail on index.lock
    List<String> command =
        new ArrayList<>(
            List.of("git", "--no-optional-locks", "--literal-pathspecs", "-C", root.toString()));
    command.addAll(List.of(args));
    if (!path.isEmpty()) {
      command.add("--");
      command.add(path);
    }
    Path out = Files.createTempFile(tmpDir, "git", ".out");
    try {
      Process process =
          new ProcessBuilder(command)
              .redirectOutput(out.toFile())
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      if (!process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        throw new IOException("git timed out: " + command);
      }
      if (process.exitValue() != 0) {
        throw new IOException("git exited with " + process.exitValue() + ": " + command);
      }
      return Files.readString(out, StandardCharsets.UTF_8);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted: " + command, e);
    } finally {
      Files.deleteIfExists(out);
    }
  }

  /** Identifies the content of a path; null when there is no file there. */
  private static String hash(Path file) throws IOException {
    if (Files.isSymbolicLink(file)) {
      return "link:" + Files.readSymbolicLink(file);
    }
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return null;
    }
    if (!Files.isRegularFile(file)) {
      return "special";
    }
    long size = Files.size(file);
    if (size > MAX_HASHED_BYTES) {
      return "large:" + size + ":" + Files.getLastModifiedTime(file).toInstant();
    }
    try (InputStream in = Files.newInputStream(file)) {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] buffer = new byte[1 << 16];
      for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
        digest.update(buffer, 0, n);
      }
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  Map<String, Object> toJson() {
    Map<String, Object> json = new LinkedHashMap<>();
    json.put("git", git);
    json.put("root", root.toString());
    json.put("scope", scope);
    json.put("head", head);
    json.put("truncated", truncated);
    json.put("files", files);
    return json;
  }

  static Snapshot fromJson(Map<?, ?> json) {
    SortedMap<String, String> files = new TreeMap<>();
    ((Map<?, ?>) json.get("files"))
        .forEach((path, hash) -> files.put((String) path, (String) hash));
    return new Snapshot(
        (Boolean) json.get("git"),
        Path.of((String) json.get("root")),
        (String) json.get("scope"),
        (String) json.get("head"),
        files,
        Set.of(),
        (Boolean) json.get("truncated"));
  }
}
