package ccsa.server;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.core.util.Separators;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Writes the OpenAPI snapshot from which the UI client is generated, to the file named by {@code
 * -Dccsa.openapi.out} (see ccsa-web/README.md). Skipped without that property.
 */
@EnabledIfSystemProperty(named = "ccsa.openapi.out", matches = ".+")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class OpenApiExportTest {

  static final Path HOME = tempDir("ccsa-openapi-home");
  static final Path CONFIG = tempDir("ccsa-openapi-config");

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry registry) {
    registry.add("ccsa.home", () -> HOME.toString());
    registry.add("ccsa.config-dir", () -> CONFIG.toString());
  }

  @Autowired TestRestTemplate rest;

  @Test
  @SuppressWarnings("unchecked")
  void export() throws IOException {
    ObjectMapper json = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    Map<String, Object> doc =
        json.readValue(rest.getForObject("/v3/api-docs", String.class), Map.class);
    // Not the random port of this run.
    ((List<Map<String, Object>>) doc.get("servers")).get(0).put("url", "http://127.0.0.1:7879");

    DefaultIndenter indent = new DefaultIndenter("  ", "\n");
    DefaultPrettyPrinter printer =
        new DefaultPrettyPrinter(
            Separators.createDefaultInstance()
                .withObjectFieldValueSpacing(Separators.Spacing.AFTER)
                .withObjectEmptySeparator("")
                .withArrayEmptySeparator(""));
    printer.indentObjectsWith(indent);
    printer.indentArraysWith(indent);
    Files.writeString(
        Path.of(System.getProperty("ccsa.openapi.out")),
        json.writer(printer).writeValueAsString(doc) + "\n");
  }

  private static Path tempDir(String prefix) {
    try {
      return Files.createTempDirectory(prefix);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
