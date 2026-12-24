package ccsa.store;

import ccsa.store.Indexer.FileState;
import ccsa.store.Indexer.SessionFiles;
import ccsa.store.Indexer.StoredFile;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Change detection of the {@link Indexer}: the state of the files on disk compared with what {@code
 * session_file} and {@code capture_file} say was indexed (path, size, mtime, head hash).
 */
final class DirtyCheck {

  /** Bytes hashed for the head hash of a file. */
  static final int HEAD_HASH_BYTES = 4096;

  private DirtyCheck() {}

  /**
   * True when the session must be parsed again: a file is new or differs from its row, or a row of
   * the session has no file any more.
   */
  static boolean isDirty(SessionFiles s, List<FileState> states, Map<String, StoredFile> stored) {
    Set<String> present = new HashSet<>();
    for (FileState st : states) {
      String key = st.path().toString();
      present.add(key);
      StoredFile row = stored.get(key);
      if (row == null
          || row.size() != st.size()
          || !sameMillis(row.mtime(), st.mtime())
          || !Objects.equals(row.headHash(), st.headHash())) {
        return true;
      }
    }
    for (Map.Entry<String, StoredFile> e : stored.entrySet()) {
      if (s.sessionId().equals(e.getValue().sessionId()) && !present.contains(e.getKey())) {
        return true;
      }
    }
    return false;
  }

  /** True when the capture log of a session appeared, changed or went since it was indexed. */
  static boolean captureChanged(FileState now, StoredFile row) {
    if (now == null || row == null) {
      return now != null || row != null;
    }
    return row.size() != now.size()
        || !sameMillis(row.mtime(), now.mtime())
        || !Objects.equals(row.headHash(), now.headHash());
  }

  /** The {@code session_file} rows by path. */
  static Map<String, StoredFile> storedFiles(Database db) {
    Map<String, StoredFile> m = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery("SELECT path, session_id, size, mtime, head_hash FROM session_file")) {
      while (rs.next()) {
        OffsetDateTime mt = rs.getObject(4, OffsetDateTime.class);
        m.put(
            rs.getString(1),
            new StoredFile(
                rs.getString(2),
                rs.getLong(3),
                mt == null ? null : mt.toInstant(),
                rs.getString(5)));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read session_file", e);
    }
    return m;
  }

  /** The {@code capture_file} rows by session id. */
  static Map<String, StoredFile> storedCaptures(Database db) {
    Map<String, StoredFile> m = new HashMap<>();
    try (Connection c = db.dataSource().getConnection();
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery("SELECT session_id, size, mtime, head_hash FROM capture_file")) {
      while (rs.next()) {
        OffsetDateTime mt = rs.getObject(3, OffsetDateTime.class);
        m.put(
            rs.getString(1),
            new StoredFile(
                rs.getString(1),
                rs.getLong(2),
                mt == null ? null : mt.toInstant(),
                rs.getString(4)));
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read capture_file", e);
    }
    return m;
  }

  private static boolean sameMillis(Instant a, Instant b) {
    if (a == null || b == null) {
      return a == b;
    }
    return a.truncatedTo(ChronoUnit.MILLIS).equals(b.truncatedTo(ChronoUnit.MILLIS));
  }

  /**
   * Reads the size, mtime and head hash of a file. When the live file does not exist and an archive
   * copy is given, those of the decompressed archive content are read instead, so they match what a
   * live file with the same bytes would give. An archive unchanged since its row was written is not
   * decompressed.
   *
   * @param row the stored state of the file, or null
   */
  static FileState stat(Path file, String sessionId, String agentId, Path archive, StoredFile row)
      throws IOException {
    if (archive != null && !Files.isRegularFile(file)) {
      if (row != null && sameMillis(row.mtime(), Files.getLastModifiedTime(archive).toInstant())) {
        return new FileState(
            file, sessionId, agentId, row.size(), row.mtime(), row.headHash(), archive);
      }
      long size;
      try (InputStream in = Archive.open(archive)) {
        size = in.transferTo(OutputStream.nullOutputStream());
      }
      Instant mtime = Files.getLastModifiedTime(archive).toInstant();
      String head;
      try (InputStream in = Archive.open(archive)) {
        head = headHash(in, size);
      }
      return new FileState(file, sessionId, agentId, size, mtime, head, archive);
    }
    long size = Files.size(file);
    Instant mtime = Files.getLastModifiedTime(file).toInstant();
    return new FileState(file, sessionId, agentId, size, mtime, headHash(file, size), null);
  }

  /** SHA-256 (hex) of the first {@link #HEAD_HASH_BYTES} bytes of the file. */
  static String headHash(Path file, long size) throws IOException {
    try (InputStream in = Files.newInputStream(file)) {
      return headHash(in, size);
    }
  }

  /**
   * SHA-256 (hex) of the first {@link #HEAD_HASH_BYTES} bytes of a stream of {@code size} bytes.
   */
  static String headHash(InputStream in, long size) throws IOException {
    int n = (int) Math.min(HEAD_HASH_BYTES, size);
    byte[] head = new byte[n];
    int read = 0;
    while (read < n) {
      int r = in.read(head, read, n - read);
      if (r < 0) {
        break;
      }
      read += r;
    }
    if (read < n) {
      head = Arrays.copyOf(head, read);
    }
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(md.digest(head));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 not available", e);
    }
  }
}
