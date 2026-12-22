package ccsa.server.export;

import ccsa.core.schema.ColumnDef;
import ccsa.core.schema.ColumnKind;
import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

/**
 * Writes export rows, one at a time, in one output format. Rows are maps keyed by the camelCase
 * column name, as produced by the extract service; the columns give the order and the headers.
 *
 * <p>Writers never close the output stream they are given; {@link #close()} finishes the document
 * only.
 */
public abstract class RowWriter implements Closeable {

  /** Excel's limit on the length of one text cell. */
  static final int XLSX_MAX_TEXT = 32_767;

  /** Rows of the XLSX sheet kept in memory; older rows are spooled to disk. */
  static final int XLSX_WINDOW = 100;

  protected final List<ColumnDef> columns;

  protected RowWriter(List<ColumnDef> columns) {
    this.columns = List.copyOf(columns);
  }

  /** Appends one row. */
  public abstract void write(Map<String, Object> row) throws IOException;

  /** Finishes the document; the output stream stays open. */
  @Override
  public abstract void close() throws IOException;

  /** RFC 4180 CSV with a header line of snake_case column names. */
  public static RowWriter csv(OutputStream out, List<ColumnDef> columns) throws IOException {
    return new Csv(out, columns);
  }

  /** A JSON array of row objects, written as it goes. */
  public static RowWriter json(OutputStream out, ObjectMapper mapper, List<ColumnDef> columns)
      throws IOException {
    return new Json(out, mapper, columns);
  }

  /** An XLSX sheet: bold header, frozen header row, typed cells, bounded memory. */
  public static RowWriter xlsx(OutputStream out, String sheetName, List<ColumnDef> columns) {
    return new Xlsx(out, sheetName, columns);
  }

  /** The text of a value as CSV and XLSX text cells show it: lists joined with {@code ;}. */
  static String text(Object v) {
    if (v == null) {
      return "";
    }
    if (v instanceof Collection<?> c) {
      return c.stream().map(RowWriter::text).collect(Collectors.joining(";"));
    }
    return v.toString();
  }

  /** Removes characters XML 1.0 forbids, which Excel cannot store. */
  static String xmlSafe(String s) {
    StringBuilder sb = null;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      boolean ok =
          c == '\t'
              || c == '\n'
              || c == '\r'
              || (c >= 0x20 && c <= 0xD7FF)
              || (c >= 0xE000 && c <= 0xFFFD)
              || Character.isSurrogate(c);
      if (!ok) {
        if (sb == null) {
          sb = new StringBuilder(s);
        }
        sb.setCharAt(i, '\uFFFD');
      }
    }
    return sb == null ? s : sb.toString();
  }

  private static final class Csv extends RowWriter {
    private final Writer w;

    Csv(OutputStream out, List<ColumnDef> columns) throws IOException {
      super(columns);
      this.w = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
      w.write(
          columns.stream().map(c -> quote(c.sqlName())).collect(Collectors.joining(",", "", "\n")));
    }

    @Override
    public void write(Map<String, Object> row) throws IOException {
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < columns.size(); i++) {
        if (i > 0) {
          sb.append(',');
        }
        sb.append(quote(text(row.get(columns.get(i).name()))));
      }
      w.write(sb.append('\n').toString());
    }

    @Override
    public void close() throws IOException {
      w.flush();
    }

    /** Same quoting as {@code ccsa.core.schema.RowCsv}. */
    static String quote(String s) {
      if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) {
        return s;
      }
      return "\"" + s.replace("\"", "\"\"") + "\"";
    }
  }

  private static final class Json extends RowWriter {
    private final JsonGenerator gen;

    Json(OutputStream out, ObjectMapper mapper, List<ColumnDef> columns) throws IOException {
      super(columns);
      this.gen = mapper.getFactory().createGenerator(out, JsonEncoding.UTF8);
      // The response stream belongs to the caller.
      gen.disable(JsonGenerator.Feature.AUTO_CLOSE_TARGET);
      gen.writeStartArray();
    }

    @Override
    public void write(Map<String, Object> row) throws IOException {
      gen.writeObject(row);
    }

    @Override
    public void close() throws IOException {
      gen.writeEndArray();
      gen.close();
    }
  }

  private static final class Xlsx extends RowWriter {
    private final OutputStream out;
    private final SXSSFWorkbook wb;
    private final Sheet sheet;
    private final CellStyle dateStyle;
    private int nextRow = 1;

    Xlsx(OutputStream out, String sheetName, List<ColumnDef> columns) {
      super(columns);
      this.out = out;
      this.wb = new SXSSFWorkbook(XLSX_WINDOW);
      this.sheet = wb.createSheet(sheetName);
      Font bold = wb.createFont();
      bold.setBold(true);
      CellStyle headerStyle = wb.createCellStyle();
      headerStyle.setFont(bold);
      this.dateStyle = wb.createCellStyle();
      dateStyle.setDataFormat(
          wb.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss"));

      Row header = sheet.createRow(0);
      for (int i = 0; i < columns.size(); i++) {
        Cell cell = header.createCell(i);
        cell.setCellValue(columns.get(i).sqlName());
        cell.setCellStyle(headerStyle);
      }
      sheet.createFreezePane(0, 1);
    }

    @Override
    public void write(Map<String, Object> row) {
      Row r = sheet.createRow(nextRow++);
      for (int i = 0; i < columns.size(); i++) {
        ColumnDef c = columns.get(i);
        setCell(r.createCell(i), c, row.get(c.name()));
      }
    }

    private void setCell(Cell cell, ColumnDef c, Object v) {
      if (v == null) {
        return;
      }
      if (v instanceof Boolean b) {
        cell.setCellValue(b);
      } else if (v instanceof Number n && c.kind() != ColumnKind.STRING) {
        cell.setCellValue(n.doubleValue());
      } else if (v instanceof Instant t) {
        cell.setCellValue(Date.from(t));
        cell.setCellStyle(dateStyle);
      } else {
        String s = xmlSafe(text(v));
        cell.setCellValue(s.length() > XLSX_MAX_TEXT ? s.substring(0, XLSX_MAX_TEXT) : s);
      }
    }

    @Override
    public void close() throws IOException {
      try {
        wb.write(out);
      } finally {
        wb.close();
      }
    }
  }
}
