package ccsa.core.capture;

import ccsa.core.capture.CaptureLog.Change;
import ccsa.core.capture.CaptureLog.Op;
import ccsa.core.capture.CaptureLog.Scope;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Reads the capture files of ccsa-hook, {@code <ccsa home>/capture/<sessionId>.jsonl}: the lines of
 * kind {@code change} and {@code session-change}. Other kinds, lines that are not such an object
 * and a last line without its newline (still being written) are skipped.
 */
public final class CaptureReader {

  private static final ObjectMapper JSON = new ObjectMapper();

  private CaptureReader() {}

  /**
   * @param log the changes of the complete lines
   * @param completeOffset the number of bytes up to and including the last newline
   */
  public record Result(CaptureLog log, long completeOffset) {}

  /**
   * The capture file name of a session. It replaces characters as ccsa-hook does, so an id can
   * never name a file outside the capture directory.
   */
  public static String fileName(String sessionId) {
    String safe = sessionId.replaceAll("[^A-Za-z0-9_-]", "_");
    return (safe.length() > 100 ? safe.substring(0, 100) : safe) + ".jsonl";
  }

  /**
   * The logs of a capture directory by session id, each read when asked for. A session without a
   * readable file has no changes.
   */
  public static Function<String, CaptureLog> directory(Path captureDir) {
    return sessionId -> {
      Path file = captureDir.resolve(fileName(sessionId));
      try {
        return Files.isRegularFile(file) ? parse(Files.readAllBytes(file)).log() : CaptureLog.EMPTY;
      } catch (IOException e) {
        throw new UncheckedIOException("cannot read " + file, e);
      }
    };
  }

  /** Parses the content of a capture file. */
  public static Result parse(byte[] content) {
    int end = content.length;
    while (end > 0 && content[end - 1] != '\n') {
      end--;
    }
    List<Change> changes = new ArrayList<>();
    for (String line : new String(content, 0, end, StandardCharsets.UTF_8).split("\n")) {
      Change change = change(line);
      if (change != null) {
        changes.add(change);
      }
    }
    return new Result(new CaptureLog(changes), end);
  }

  private static Change change(String line) {
    JsonNode json;
    try {
      json = JSON.readTree(line);
    } catch (JsonProcessingException e) {
      return null;
    }
    Scope scope =
        switch (String.valueOf(text(json, "kind"))) {
          case "change" -> Scope.CALL;
          case "session-change" -> Scope.SESSION;
          default -> null;
        };
    String path = text(json, "path");
    Op op =
        switch (String.valueOf(text(json, "op"))) {
          case "created" -> Op.CREATED;
          case "modified" -> Op.MODIFIED;
          case "deleted" -> Op.DELETED;
          default -> null;
        };
    if (scope == null || path == null || op == null) {
      return null;
    }
    return new Change(
        scope, text(json, "toolUseId"), text(json, "cmd"), path, op, instant(text(json, "ts")));
  }

  private static Instant instant(String ts) {
    try {
      return ts == null ? null : Instant.parse(ts);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static String text(JsonNode json, String field) {
    JsonNode v = json == null ? null : json.get(field);
    return v != null && v.isTextual() && !v.asText().isEmpty() ? v.asText() : null;
  }
}
