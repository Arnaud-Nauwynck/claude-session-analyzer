package ccsa.server.export;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.schema.ColumnDef;
import ccsa.core.schema.ColumnKind;
import ccsa.core.schema.FilterType;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class RowWriterTest {

  private static final List<ColumnDef> TS =
      List.of(
          new ColumnDef(
              "ts",
              "ts",
              "java.time.Instant",
              ColumnKind.STRING,
              FilterType.values()[0],
              List.of(),
              false,
              List.of(),
              true,
              false,
              "",
              false,
              false));

  private static XSSFWorkbook read(int maxRows, int rows) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    RowWriter w = new RowWriter.Xlsx(out, "E03", TS, maxRows);
    for (int i = 0; i < rows; i++) {
      w.write(Map.of("ts", Instant.parse("2026-01-01T23:30:00Z")));
    }
    w.close();
    return new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()));
  }

  @Test
  void xlsxTimesAreUtcWhateverTheJvmZone() throws IOException {
    TimeZone zone = TimeZone.getDefault();
    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"));
    try (XSSFWorkbook wb = read(RowWriter.XLSX_MAX_ROWS, 1)) {
      var cell = wb.getSheetAt(0).getRow(1).getCell(0);
      assertThat(cell.getLocalDateTimeCellValue())
          .isEqualTo(LocalDateTime.parse("2026-01-01T23:30:00"));
      assertThat(cell.getCellStyle().getDataFormatString()).contains("UTC");
    } finally {
      TimeZone.setDefault(zone);
    }
  }

  @Test
  void rowsPastTheSheetLimitContinueOnFurtherSheets() throws IOException {
    // Three rows a sheet: the header and two data rows.
    try (XSSFWorkbook wb = read(3, 5)) {
      assertThat(wb.getNumberOfSheets()).isEqualTo(3);
      assertThat(wb.getSheetName(1)).isEqualTo("E03 2");
      assertThat(wb.getSheetAt(1).getRow(0).getCell(0).getStringCellValue()).isEqualTo("ts");
      assertThat(wb.getSheetAt(2).getLastRowNum()).isEqualTo(1);
    }
  }
}
