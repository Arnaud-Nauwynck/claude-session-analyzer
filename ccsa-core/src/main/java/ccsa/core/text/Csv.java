package ccsa.core.text;

import java.util.regex.Pattern;

/**
 * The one CSV cell writer: RFC 4180 quoting, and no spreadsheet formulas. Transcripts hold text
 * from web pages and tool output, so a cell starting with {@code = + - @}, a tab or a carriage
 * return is prefixed with {@code '}, which a spreadsheet shows as text. Numbers are left alone.
 */
public final class Csv {

  private static final Pattern NUMBER = Pattern.compile("[+-]?\\d+(\\.\\d+)?([eE][+-]?\\d+)?");

  private Csv() {}

  /** The cell as it is written to the file. */
  public static String cell(String s) {
    String v = isFormula(s) ? "'" + s : s;
    if (v.indexOf(',') < 0 && v.indexOf('"') < 0 && v.indexOf('\n') < 0 && v.indexOf('\r') < 0) {
      return v;
    }
    return "\"" + v.replace("\"", "\"\"") + "\"";
  }

  private static boolean isFormula(String s) {
    return !s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0 && !NUMBER.matcher(s).matches();
  }
}
