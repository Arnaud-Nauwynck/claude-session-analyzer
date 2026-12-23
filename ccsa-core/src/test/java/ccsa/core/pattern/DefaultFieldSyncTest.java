package ccsa.core.pattern;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The web UI repeats {@code PatternCompiler.defaultField}: both must name the same fields. */
class DefaultFieldSyncTest {

  private static final Path MODEL = Path.of("../ccsa-web/src/app/pages/patterns/pattern-model.ts");

  @Test
  void webUsesTheSameDefaultFields() throws IOException {
    String source = Files.readString(MODEL);
    String table = source.substring(source.indexOf("const DEFAULT_FIELDS"));
    table = table.substring(0, table.indexOf("};"));
    Map<String, String> web = new LinkedHashMap<>();
    Matcher m = Pattern.compile("(\\w+): '(\\w+)'").matcher(table);
    while (m.find()) {
      web.put(m.group(1), m.group(2));
    }
    assertThat(web).containsKeys("Edit", "MultiEdit", "NotebookEdit", "NotebookRead");
    web.forEach(
        (tool, field) -> {
          String server = PatternCompiler.defaultField(tool);
          // the server reads the url of WebFetch through a pseudo field
          assertThat(server).as(tool).endsWith(field);
        });
  }
}
