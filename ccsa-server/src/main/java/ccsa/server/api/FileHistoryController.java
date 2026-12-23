package ccsa.server.api;

import ccsa.core.secondary.FileHistoryReader;
import ccsa.core.secondary.FileHistoryReader.Version;
import ccsa.server.api.TranscriptService.FileRef;
import ccsa.server.config.CcsaProperties;
import ccsa.server.redact.RedactionService;
import ccsa.store.Database;
import ccsa.store.FileQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The before and after of a written file, from the {@code file-history/} backups. */
@RestController
@RequestMapping("/api/v1/files")
@Tag(name = "files")
public class FileHistoryController {

  /**
   * The backups of one file in one session.
   *
   * @param versions oldest first; empty when the session kept no backup of the file
   * @param current the content of the file now; null when there is no backup, or the file is gone
   *     or cannot be shown
   */
  public record FileHistory(
      long pathId, String sessionId, List<Version> versions, String current) {}

  private final Database db;
  private final RedactionService redaction;
  private final CcsaProperties props;

  private final TranscriptService transcripts;

  FileHistoryController(
      Database db,
      RedactionService redaction,
      CcsaProperties props,
      TranscriptService transcripts) {
    this.transcripts = transcripts;
    this.db = db;
    this.redaction = redaction;
    this.props = props;
  }

  @GetMapping("/{pathId}/history")
  @Operation(
      operationId = "getFileHistory",
      summary =
          "Backed up versions of a file in a session, and its current content, secrets masked")
  public ResponseEntity<FileHistory> history(
      @PathVariable("pathId") long pathId, @RequestParam("session") String session) {
    if (FileQuery.node(db, pathId).isEmpty()) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no path " + pathId);
    }
    Set<String> absPaths = new TreeSet<>();
    String cwd = null;
    String sql =
        """
        SELECT DISTINCT f.abs_path, s.cwd FROM file_event f
          JOIN session s ON s.session_id = f.session_id
         WHERE f.path_id = ? AND f.session_id = ?
        """;
    try (Connection c = db.dataSource().getConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setLong(1, pathId);
      ps.setString(2, session);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          absPaths.add(rs.getString(1));
          cwd = rs.getString(2);
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException("cannot read the events of path " + pathId, e);
    }
    List<Version> versions = List.of();
    String current = null;
    if (!absPaths.isEmpty()) {
      List<Path> temps = new ArrayList<>();
      try {
        List<Path> files = new ArrayList<>();
        for (FileRef ref : transcripts.files(session)) {
          Path file = TranscriptService.readable(ref, temps);
          if (file != null) {
            files.add(file);
          }
        }
        versions = FileHistoryReader.read(props.claudeConfigDir(), session, files, cwd, absPaths);
        // Only a file the session backed up, so wrote, is read from the working tree.
        if (!versions.isEmpty()) {
          current = FileHistoryReader.current(absPaths);
        }
      } catch (IOException e) {
        throw new IllegalStateException("cannot read the history of path " + pathId, e);
      } finally {
        TranscriptService.deleteAll(temps);
      }
    }
    List<Version> masked =
        versions.stream()
            .map(
                v ->
                    new Version(
                        v.version(), v.backupTime(), v.existed(), redaction.apply(v.content())))
            .toList();
    return redaction
        .mark(ResponseEntity.ok())
        .body(new FileHistory(pathId, session, masked, redaction.apply(current)));
  }
}
