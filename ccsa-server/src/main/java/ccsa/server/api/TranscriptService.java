package ccsa.server.api;

import ccsa.core.model.Entry;
import ccsa.core.parse.SessionFileParser;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import ccsa.store.Archive;
import ccsa.store.Database;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Reads the transcripts of a session: the live JSONL files, or their archive copies. Parsed
 * sessions are kept while their files do not change, so paging through one session parses it once.
 */
@Service
class TranscriptService {

  /** Most sessions kept. */
  private static final int MAX_CACHED = 8;

  /** Most transcript bytes kept, besides the latest session. */
  private static final long MAX_CACHED_BYTES = 128L * 1024 * 1024;

  /** A JSONL file of a session: the live path and, once archived, the archive path. */
  record FileRef(String path, String archived) {}

  /** The state of one file as it is read. */
  private record FileKey(String path, Path read, long size, Instant mtime) {}

  private record Cached(List<FileKey> key, Session session, long bytes) {}

  private final Database db;

  /** By session id, least recently used first. */
  private final Map<String, Cached> cache = new LinkedHashMap<>(16, 0.75f, true);

  TranscriptService(Database db) {
    this.db = db;
  }

  /** The indexed files of a session; empty when the session is unknown. */
  List<FileRef> files(String sessionId) {
    List<FileRef> out = new ArrayList<>();
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT path, archived_path FROM session_file WHERE session_id = ? ORDER BY path")) {
      ps.setString(1, sessionId);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          out.add(new FileRef(rs.getString(1), rs.getString(2)));
        }
      }
      return out;
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read the files of session " + sessionId, e);
    }
  }

  /** The assembled session, or empty when none of its files can be read. */
  Optional<Session> session(String sessionId) throws IOException {
    List<FileKey> key = new ArrayList<>();
    for (FileRef ref : files(sessionId)) {
      Path read = existing(ref);
      if (read != null) {
        BasicFileAttributes a = Files.readAttributes(read, BasicFileAttributes.class);
        key.add(new FileKey(ref.path(), read, a.size(), a.lastModifiedTime().toInstant()));
      }
    }
    if (key.isEmpty()) {
      return Optional.empty();
    }
    synchronized (cache) {
      Cached hit = cache.get(sessionId);
      if (hit != null && hit.key().equals(key)) {
        return Optional.of(hit.session());
      }
    }
    List<SourceFile> sources = new ArrayList<>();
    for (FileKey file : key) {
      // Under the live path, also when read from the archive: the assembler goes by the file names.
      Path live = Path.of(file.path());
      List<Entry> entries = new ArrayList<>();
      if (file.read().equals(live)) {
        SessionFileParser.parse(live, entries::add);
      } else {
        try (InputStream in = Archive.open(file.read())) {
          SessionFileParser.parse(live, in, entries::add);
        }
      }
      sources.add(new SourceFile(live, entries));
    }
    Session session = SessionAssembler.assemble(sessionId, sources);
    put(sessionId, new Cached(key, session, key.stream().mapToLong(FileKey::size).sum()));
    return Optional.of(session);
  }

  private void put(String sessionId, Cached value) {
    synchronized (cache) {
      cache.put(sessionId, value);
      long bytes = cache.values().stream().mapToLong(Cached::bytes).sum();
      Iterator<Cached> oldest = cache.values().iterator();
      while (cache.size() > 1 && (cache.size() > MAX_CACHED || bytes > MAX_CACHED_BYTES)) {
        bytes -= oldest.next().bytes();
        oldest.remove();
      }
    }
  }

  /** The live file, else the archive copy, else null. */
  private static Path existing(FileRef ref) {
    Path live = Path.of(ref.path());
    if (Files.isRegularFile(live)) {
      return live;
    }
    if (ref.archived() == null) {
      return null;
    }
    Path archived = Path.of(ref.archived());
    return Files.isRegularFile(archived) ? archived : null;
  }

  /**
   * The readable JSONL of a file: the live file, else its decompressed archive copy, which is added
   * to {@code temps} and must be deleted by the caller. Null when neither exists.
   */
  static Path readable(FileRef ref, List<Path> temps) throws IOException {
    Path file = existing(ref);
    if (file == null || file.equals(Path.of(ref.path()))) {
      return file;
    }
    Path tmp = Files.createTempFile("ccsa-archive-", ".jsonl");
    temps.add(tmp);
    try (InputStream in = Archive.open(file)) {
      Files.copy(in, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
    return tmp;
  }

  static void deleteAll(List<Path> temps) {
    for (Path p : temps) {
      try {
        Files.deleteIfExists(p);
      } catch (IOException ignored) {
        // a temp copy that cannot be removed is left for the OS to clean up
      }
    }
  }
}
