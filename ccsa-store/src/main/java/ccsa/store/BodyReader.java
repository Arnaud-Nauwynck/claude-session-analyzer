package ccsa.store;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Reads the bytes of a {@code SourcePos} (file, byte offset, length) on demand, for entry and
 * tool_result bodies that are not stored in the database.
 *
 * <p>The live JSONL file is used while it still exists and its head matches the hash recorded at
 * index time: the head check catches a file that was replaced under the same path. Otherwise the
 * bytes come from the archive copy, decompressed and skipped up to the offset. The archive has the
 * same bytes as the source, so the offset means the same in both.
 */
public final class BodyReader {

  private BodyReader() {}

  /**
   * Reads the bytes of a source position.
   *
   * @param file the source JSONL file (absolute path, as stored in {@code session_file.path})
   * @param headHash the head hash recorded for the file at index time, may be null
   * @param archived the archive path recorded in {@code session_file.archived_path}, may be null
   * @param offset the byte offset in the file
   * @param length the number of bytes
   * @return the bytes
   * @throws IOException if neither the live file nor an archive can supply the bytes
   */
  public static byte[] read(Path file, String headHash, Path archived, long offset, int length)
      throws IOException {
    Objects.requireNonNull(file, "file");
    if (offset < 0 || length < 0) {
      throw new IllegalArgumentException("negative offset or length");
    }
    if (liveMatches(file, headHash)) {
      try {
        return readLive(file, offset, length);
      } catch (IOException | RuntimeException e) {
        // The file changed or vanished between the check and the read: fall back to the archive.
      }
    }
    if (archived == null) {
      throw new IOException("no live file or archive for " + file);
    }
    return readArchive(archived, offset, length);
  }

  /**
   * Reads many positions while checking each live file once and decompressing each archive once, as
   * long as the positions of one file are asked for together and by ascending offset. Not
   * thread-safe.
   */
  static final class Sequential implements AutoCloseable {
    private final Map<Path, Boolean> live = new HashMap<>();
    private Path open;
    private DataInputStream stream;
    private long position;

    /** As {@link BodyReader#read}. */
    byte[] read(Path file, String headHash, Path archived, long offset, int length)
        throws IOException {
      if (offset < 0 || length < 0) {
        throw new IllegalArgumentException("negative offset or length");
      }
      Boolean matches = live.get(file);
      if (matches == null) {
        matches = liveMatches(file, headHash);
        live.put(file, matches);
      }
      if (matches) {
        try {
          return readLive(file, offset, length);
        } catch (IOException | RuntimeException e) {
          // The file changed or vanished since the check: fall back to the archive.
        }
      }
      if (archived == null) {
        throw new IOException("no live file or archive for " + file);
      }
      if (!archived.equals(open) || offset < position) {
        close();
        stream = new DataInputStream(Archive.open(archived));
        open = archived;
      }
      try {
        skipFully(stream, offset - position);
        byte[] out = new byte[length];
        stream.readFully(out);
        position = offset + length;
        return out;
      } catch (IOException e) {
        close();
        throw e;
      }
    }

    @Override
    public void close() throws IOException {
      InputStream in = stream;
      stream = null;
      open = null;
      position = 0;
      if (in != null) {
        in.close();
      }
    }
  }

  /**
   * Reads a body by its file path, looking the file up in {@code session_file}.
   *
   * @param db the database holding {@code session_file}
   * @param file the source JSONL file
   * @param offset the byte offset in the file
   * @param length the number of bytes
   * @throws IOException if the file is unknown or its bytes cannot be read
   */
  public static byte[] readIndexed(Database db, Path file, long offset, int length)
      throws IOException {
    String head = null;
    String archived = null;
    try (var c = db.dataSource().getConnection();
        var ps =
            c.prepareStatement(
                "SELECT head_hash, archived_path FROM session_file WHERE path = ?")) {
      ps.setString(1, file.toAbsolutePath().normalize().toString());
      try (var rs = ps.executeQuery()) {
        if (!rs.next()) {
          throw new IOException("not an indexed file: " + file);
        }
        head = rs.getString(1);
        archived = rs.getString(2);
      }
    } catch (java.sql.SQLException e) {
      throw new IOException("cannot look up " + file, e);
    }
    return read(file, head, archived == null ? null : Path.of(archived), offset, length);
  }

  private static boolean liveMatches(Path file, String headHash) throws IOException {
    if (!Files.isRegularFile(file)) {
      return false;
    }
    if (headHash == null) {
      return true;
    }
    return headHash.equals(DirtyCheck.headHash(file, Files.size(file)));
  }

  private static byte[] readLive(Path file, long offset, int length) throws IOException {
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
      if (offset + length > raf.length()) {
        throw new EOFException("range past end of " + file);
      }
      byte[] out = new byte[length];
      raf.seek(offset);
      raf.readFully(out);
      return out;
    }
  }

  private static byte[] readArchive(Path copy, long offset, int length) throws IOException {
    try (InputStream in = Archive.open(copy);
        DataInputStream din = new DataInputStream(in)) {
      skipFully(din, offset);
      byte[] out = new byte[length];
      din.readFully(out);
      return out;
    }
  }

  private static void skipFully(InputStream in, long n) throws IOException {
    long left = n;
    while (left > 0) {
      long skipped = in.skip(left);
      if (skipped <= 0) {
        if (in.read() < 0) {
          throw new EOFException("archive shorter than offset");
        }
        skipped = 1;
      }
      left -= skipped;
    }
  }
}
