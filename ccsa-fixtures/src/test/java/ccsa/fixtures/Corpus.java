package ccsa.fixtures;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/** Locates the redacted session corpus shipped in this test-jar. */
public final class Corpus {
  private Corpus() {}

  /** Classpath root of the corpus ({@code corpus/}). */
  public static URL root() {
    URL url = Corpus.class.getClassLoader().getResource("corpus/README.md");
    if (url == null) {
      throw new IllegalStateException("corpus/README.md not found on the classpath");
    }
    return url;
  }

  /**
   * Filesystem path of the corpus root. For an unpacked classpath directory this is a plain path;
   * when the corpus is inside a jar (for example the benchmark jar) the jar is opened as a zip
   * filesystem, so the same path API works.
   */
  public static Path rootPath() {
    try {
      URI uri = root().toURI();
      if ("jar".equals(uri.getScheme())) {
        try {
          FileSystems.newFileSystem(uri, Map.of());
        } catch (FileSystemAlreadyExistsException alreadyOpen) {
          // Opened by an earlier call; reuse it.
        }
      }
      return Path.of(uri).getParent();
    } catch (URISyntaxException | IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Filesystem path of one fixture directory, e.g. {@code path("syn-truncated")}. */
  public static Path path(String name) {
    Path p = rootPath().resolve(name);
    if (!Files.isDirectory(p)) {
      throw new IllegalArgumentException("no corpus fixture named " + name);
    }
    return p;
  }

  /**
   * A directory on the default file system holding a copy of one fixture. Use this when the path is
   * handed to code that resolves it against the working directory (a command line argument): inside
   * a jar the path from {@link #path} is a zip path whose {@code toString()} is not an OS path. The
   * copy is made once per fixture and removed when the JVM exits.
   */
  public static synchronized Path materialize(String name) {
    return MATERIALIZED.computeIfAbsent(name, Corpus::copyToTempDir);
  }

  private static final Map<String, Path> MATERIALIZED = new LinkedHashMap<>();

  private static Path copyToTempDir(String name) {
    Path src = path(name);
    try {
      Path dst = Files.createTempDirectory("ccsa-fixture-" + name + "-");
      Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteTree(dst)));
      try (Stream<Path> walk = Files.walk(src)) {
        for (Path p : walk.toList()) {
          Path target = dst.resolve(src.relativize(p).toString());
          if (Files.isDirectory(p)) {
            Files.createDirectories(target);
          } else {
            Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
          }
        }
      }
      return dst;
    } catch (IOException e) {
      throw new IllegalStateException("cannot copy fixture " + name, e);
    }
  }

  private static void deleteTree(Path dir) {
    try (Stream<Path> walk = Files.walk(dir)) {
      walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
    } catch (IOException e) {
      // Best effort: a temp directory left behind is harmless.
    }
  }

  /** Names of all fixtures listed in {@code manifest.yaml}, in manifest order. */
  public static List<String> fixtures() {
    return List.copyOf(manifest().keySet());
  }

  /** Coverage features of one fixture, as listed in {@code manifest.yaml}. */
  public static Set<String> features(String fixture) {
    Set<String> f = manifest().get(fixture);
    if (f == null) {
      throw new IllegalArgumentException("no corpus fixture named " + fixture);
    }
    return new TreeSet<>(f);
  }

  /**
   * Parses the manifest: fixture name to its feature list. Accepts only the layout the file uses.
   */
  static Map<String, Set<String>> manifest() {
    Path file = rootPath().resolve("manifest.yaml");
    Map<String, Set<String>> result = new LinkedHashMap<>();
    String current = null;
    try {
      for (String line : Files.readAllLines(file)) {
        String t = line.strip();
        if (line.startsWith("  - name: ")) {
          current = t.substring("- name: ".length());
          result.put(current, new TreeSet<>());
        } else if (current != null && line.startsWith("    features: [")) {
          String body = t.substring("features: [".length(), t.length() - 1);
          List<String> items = new ArrayList<>();
          for (String s : body.split(",")) {
            if (!s.isBlank()) {
              items.add(s.strip());
            }
          }
          result.get(current).addAll(items);
        }
      }
    } catch (IOException e) {
      throw new IllegalStateException("cannot read " + file, e);
    }
    return result;
  }
}
