package ccsa.server;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.store.Database;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Streamed full-result exports of an extract: CSV, XLSX (read back with POI) and JSON, with the
 * grid filter honoured, the row set larger than one cursor fetch, and bad requests refused early.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ExportEndpointsTest {

  static final String S1 = "sess-export-1";
  static final String S2 = "sess-export-2";

  /** Prompts seeded for S1 on top of the two named ones; more than one cursor fetch. */
  static final int BULK = 1_200;

  static final Path HOME = tempDir("ccsa-export-home");

  private static final ObjectMapper JSON = new ObjectMapper();

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
  }

  @Autowired TestRestTemplate rest;
  @Autowired Database db;

  @BeforeAll
  void seed() throws Exception {
    try (Connection c = db.dataSource().getConnection()) {
      exec(
          c,
          "MERGE INTO project (encoded_dir, cwd, display_name) KEY (encoded_dir) VALUES (?, ?, ?)",
          "-export-proj",
          "/export/proj",
          "export proj");
      exec(
          c,
          "MERGE INTO session (session_id, project, start, \"end\", turns) KEY (session_id)"
              + " VALUES (?, ?, ?, ?, 1)",
          S1,
          "-export-proj",
          ts("2026-12-20T10:00:00Z"),
          ts("2026-12-20T10:10:00Z"));
      exec(
          c,
          "MERGE INTO session (session_id, project, start, \"end\", turns) KEY (session_id)"
              + " VALUES (?, ?, ?, ?, 1)",
          S2,
          "-export-proj",
          ts("2026-12-20T11:00:00Z"),
          ts("2026-12-20T11:05:00Z"));

      exec(
          c,
          "INSERT INTO prompt (session_id, entry_uuid, ts, text, length) VALUES (?, ?, ?, ?, ?)",
          S1,
          "uuid-x-first",
          ts("2026-12-20T10:00:00Z"),
          "first, \"quoted\" prompt",
          24);
      exec(
          c,
          "INSERT INTO prompt (session_id, entry_uuid, ts, text, length) VALUES (?, ?, ?, ?, ?)",
          S2,
          "uuid-x-other",
          ts("2026-12-20T11:00:00Z"),
          "other session",
          13);
      try (PreparedStatement ps =
          c.prepareStatement(
              "INSERT INTO prompt (session_id, entry_uuid, ts, text, length) VALUES (?, ?, ?, ?, ?)")) {
        for (int i = 0; i < BULK; i++) {
          ps.setString(1, S1);
          ps.setString(2, "uuid-bulk-" + i);
          ps.setObject(3, ts("2026-12-20T10:00:00Z"));
          ps.setString(4, "bulk " + i);
          ps.setInt(5, 6);
          ps.addBatch();
        }
        ps.executeBatch();
      }
    }
  }

  @Test
  void csvExportStreamsEveryRowWithHeaderAndFilename() {
    ResponseEntity<String> r =
        rest.getForEntity("/api/v1/extracts/E08/export?format=csv", String.class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getHeaders().getContentType().toString()).startsWith("text/csv");
    assertThat(r.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
        .matches("attachment; filename=\"E08-\\d{8}\\.csv\"");
    assertThat(r.getHeaders().getFirst("X-Ccsa-Redaction")).isEqualTo("enabled");

    String[] lines = r.getBody().split("\n");
    assertThat(lines[0]).startsWith("session_id,");
    assertThat(lines).hasSize(BULK + 3);
    assertThat(r.getBody()).contains("\"first, \"\"quoted\"\" prompt\"");
  }

  @Test
  void csvHonoursTheFilterModelOfThePostVariant() {
    String body =
        "{\"filterModel\":{\"sessionId\":{\"filterType\":\"text\",\"type\":\"equals\","
            + "\"filter\":\""
            + S2
            + "\"}}}";
    ResponseEntity<String> r = postJson("/api/v1/extracts/E08/export?format=csv", body);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    String[] lines = r.getBody().split("\n");
    assertThat(lines).hasSize(2);
    assertThat(lines[1]).contains(S2).contains("other session");
  }

  @Test
  void jsonExportIsAnArrayOfEveryRow() throws IOException {
    ResponseEntity<String> r =
        rest.getForEntity(
            "/api/v1/extracts/E08/export?format=json&request={r}",
            String.class,
            "{\"filterModel\":{\"sessionId\":{\"filterType\":\"text\",\"type\":\"equals\","
                + "\"filter\":\""
                + S1
                + "\"}}}");
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).endsWith(".json\"");
    JsonNode rows = JSON.readTree(r.getBody());
    assertThat(rows.isArray()).isTrue();
    assertThat(rows).hasSize(BULK + 1);
    assertThat(rows.get(0).get("sessionId").asText()).isEqualTo(S1);
  }

  @Test
  void xlsxExportReadsBackWithHeaderAndRows() throws IOException {
    ResponseEntity<byte[]> r =
        rest.getForEntity("/api/v1/extracts/E08/export?format=xlsx", byte[].class);
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(r.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).endsWith(".xlsx\"");

    try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(r.getBody()))) {
      var sheet = wb.getSheetAt(0);
      assertThat(sheet.getLastRowNum()).isEqualTo(BULK + 2);
      Row header = sheet.getRow(0);
      assertThat(header.getCell(0).getStringCellValue()).isEqualTo("session_id");
      assertThat(sheet.getPaneInformation()).isNotNull();
      assertThat(sheet.getPaneInformation().getHorizontalSplitPosition()).isEqualTo((short) 1);

      int textCol = -1;
      for (Cell cell : header) {
        if ("text".equals(cell.getStringCellValue())) {
          textCol = cell.getColumnIndex();
        }
      }
      assertThat(textCol).isGreaterThanOrEqualTo(0);
      boolean quoted = false;
      for (int i = 1; i <= sheet.getLastRowNum(); i++) {
        if ("first, \"quoted\" prompt"
            .equals(sheet.getRow(i).getCell(textCol).getStringCellValue())) {
          quoted = true;
        }
      }
      assertThat(quoted).isTrue();
    }
  }

  @Test
  void unknownFormatIsBadRequest() {
    assertThat(
            rest.getForEntity("/api/v1/extracts/E08/export?format=xml", String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void groupedExportIsBadRequest() {
    ResponseEntity<String> r =
        postJson("/api/v1/extracts/E08/export?format=csv", "{\"groupBy\":[\"sessionId\"]}");
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void unknownFilterColumnIsBadRequestBeforeAnyBytesAreWritten() {
    ResponseEntity<String> r =
        postJson(
            "/api/v1/extracts/E08/export?format=csv",
            "{\"filterModel\":{\"noSuchColumn\":{\"filterType\":\"text\",\"type\":\"equals\","
                + "\"filter\":\"x\"}}}");
    assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void unknownExtractIsNotFound() {
    assertThat(
            rest.getForEntity("/api/v1/extracts/E04/export?format=csv", String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  private ResponseEntity<String> postJson(String url, String json) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_JSON);
    return rest.exchange(url, HttpMethod.POST, new HttpEntity<>(json, headers), String.class);
  }

  private static void exec(Connection c, String sql, Object... args) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setObject(i + 1, args[i]);
      }
      ps.executeUpdate();
    }
  }

  private static OffsetDateTime ts(String iso) {
    return OffsetDateTime.parse(iso);
  }

  private static Path tempDir(String prefix) {
    try {
      return Files.createTempDirectory(prefix);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
