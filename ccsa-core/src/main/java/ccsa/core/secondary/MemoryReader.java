package ccsa.core.secondary;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** The auto memory of a project: {@code projects/<encoded-cwd>/memory/}. */
public final class MemoryReader {

  private static final String INDEX = "MEMORY.md";

  /** One Markdown file of the memory directory. */
  public record MemoryFile(String name, String content) {}

  private MemoryReader() {}

  /**
   * The {@code MEMORY.md} index first, then the topic files by name. Empty when the project has no
   * memory. Files that are not readable text (too large, binary, links) are left out.
   */
  public static List<MemoryFile> read(Path configDir, String encodedDir) throws IOException {
    if (!TextFiles.isPlainName(encodedDir)) {
      return List.of();
    }
    Path dir = configDir.resolve("projects").resolve(encodedDir).resolve("memory");
    if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
      return List.of();
    }
    List<MemoryFile> out = new ArrayList<>();
    try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.md")) {
      for (Path file : files) {
        String content = TextFiles.read(file);
        if (content != null) {
          out.add(new MemoryFile(file.getFileName().toString(), content));
        }
      }
    }
    out.sort(
        Comparator.comparing((MemoryFile f) -> !f.name().equals(INDEX))
            .thenComparing(MemoryFile::name));
    return out;
  }
}
