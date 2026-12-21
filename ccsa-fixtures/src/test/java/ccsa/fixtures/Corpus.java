package ccsa.fixtures;

import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;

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

  /** Filesystem path of the corpus root, when the test-jar is unpacked (module tests). */
  public static Path rootPath() {
    try {
      return Path.of(root().toURI()).getParent();
    } catch (URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }
}
