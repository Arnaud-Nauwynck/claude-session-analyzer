package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.text.Csv;
import org.junit.jupiter.api.Test;

class CsvTest {

  @Test
  void neutralisesFormulasButNotNumbers() {
    assertThat(Csv.cell("=HYPERLINK(\"http://x\")")).isEqualTo("\"'=HYPERLINK(\"\"http://x\"\")\"");
    assertThat(Csv.cell("+cmd")).isEqualTo("'+cmd");
    assertThat(Csv.cell("-rf /")).isEqualTo("'-rf /");
    assertThat(Csv.cell("@SUM(A1)")).isEqualTo("'@SUM(A1)");
    assertThat(Csv.cell("-12.5")).isEqualTo("-12.5");
    assertThat(Csv.cell("a=b")).isEqualTo("a=b");
    assertThat(Csv.cell("")).isEmpty();
  }
}
