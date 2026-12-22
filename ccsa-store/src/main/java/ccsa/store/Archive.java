package ccsa.store;

import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/**
 * Compressed copies of the indexed JSONL files, kept after Claude Code deletes its transcripts.
 *
 * <p>Layout (PRD, "Ingest pipeline" step 6): the main file of session {@code S} is archived to
 * {@code <root>/S.jsonl.zst}, a subagent file {@code A} to {@code <root>/S/subagents/A.jsonl.zst}.
 * A copy holds the exact bytes of the source file, so {@code SourcePos} byte offsets stay valid in
 * the archive too.
 *
 * <p>Each archive is rewritten in full when its source is indexed again (a rewrite is acceptable
 * per the PRD). The copy goes to a temporary file first and is moved into place atomically.
 */
public final class Archive {

  /** zstd compression level: a good ratio at low CPU cost for JSONL text. */
  static final int LEVEL = 9;

  private static final String SUFFIX = ".jsonl.zst";
  private static final String SUBAGENTS = "subagents";

  private final Path root;

  /**
   * @param root the archive directory, created on first use
   */
  public Archive(Path root) {
    this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
  }

  /** The archive directory. */
  public Path root() {
    return root;
  }

  /**
   * The archive path of a session file.
   *
   * @param sessionId the session id
   * @param agentId the agent id of a subagent file, or null for the main file
   */
  public Path pathFor(String sessionId, String agentId) {
    if (agentId == null) {
      return root.resolve(sessionId + SUFFIX);
    }
    return root.resolve(sessionId).resolve(SUBAGENTS).resolve(agentId + SUFFIX);
  }

  /**
   * Copies {@code source} compressed to its archive path, replacing any earlier copy.
   *
   * @return the archive path
   */
  public Path store(Path source, String sessionId, String agentId) throws IOException {
    Path target = pathFor(sessionId, agentId);
    Files.createDirectories(target.getParent());
    Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
    try (InputStream in = Files.newInputStream(source);
        OutputStream out = new ZstdOutputStream(Files.newOutputStream(tmp), LEVEL)) {
      in.transferTo(out);
    }
    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    return target;
  }

  /**
   * Opens an archive for reading, decompressing as it is read.
   *
   * @throws IOException if the archive does not exist or is not valid zstd
   */
  public static InputStream open(Path archived) throws IOException {
    return new ZstdInputStream(Files.newInputStream(archived));
  }
}
