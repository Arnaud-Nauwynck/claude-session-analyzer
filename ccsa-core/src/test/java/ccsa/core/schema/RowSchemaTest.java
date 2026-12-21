package ccsa.core.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class RowSchemaTest {

  enum Phase {
    PLAN,
    RUN
  }

  /** One component of every kind, plus the annotation options. */
  record Sample(
      @Id String sessionId,
      @Ref String entryUuid,
      @Column(
              name = "tool",
              groupable = true,
              aggs = {Aggregation.COUNT},
              description = "tool name")
          String toolName,
      @Column(text = true, hidden = true) String body,
      int turns,
      @Column(aggs = {Aggregation.SUM, Aggregation.AVG, Aggregation.P95}) long tokens,
      @Column(aggs = {Aggregation.AVG}) double ratio,
      boolean failed,
      Instant start,
      Duration elapsed,
      Phase phase,
      JsonNode raw,
      List<String> files) {}

  private static final Sample SAMPLE =
      new Sample(
          "sess-1",
          "uuid-1",
          "Bash",
          "body, \"quoted\"",
          3,
          10L,
          0.5,
          true,
          Instant.parse("2026-01-02T03:04:05Z"),
          Duration.ofMillis(1500),
          Phase.RUN,
          JsonNodeFactory.instance.objectNode().put("k", 1),
          List.of("a.txt", "b.txt"));

  @Test
  void columnsFollowComponentOrderWithNamesAndKinds() {
    RowSchema s = RowSchema.of(Sample.class);
    List<String> names = s.columns().stream().map(ColumnDef::name).toList();
    assertThat(names)
        .containsExactly(
            "sessionId",
            "entryUuid",
            "tool",
            "body",
            "turns",
            "tokens",
            "ratio",
            "failed",
            "start",
            "elapsed",
            "phase",
            "raw",
            "files");

    assertThat(kindOf(s, "sessionId")).isEqualTo(ColumnKind.STRING);
    assertThat(kindOf(s, "body")).isEqualTo(ColumnKind.TEXT);
    assertThat(kindOf(s, "turns")).isEqualTo(ColumnKind.INT);
    assertThat(kindOf(s, "tokens")).isEqualTo(ColumnKind.LONG);
    assertThat(kindOf(s, "ratio")).isEqualTo(ColumnKind.DOUBLE);
    assertThat(kindOf(s, "failed")).isEqualTo(ColumnKind.BOOL);
    assertThat(kindOf(s, "start")).isEqualTo(ColumnKind.INSTANT);
    assertThat(kindOf(s, "elapsed")).isEqualTo(ColumnKind.DURATION);
    assertThat(kindOf(s, "phase")).isEqualTo(ColumnKind.ENUM);
    assertThat(kindOf(s, "raw")).isEqualTo(ColumnKind.JSON);
    assertThat(kindOf(s, "files")).isEqualTo(ColumnKind.STRING_ARRAY);
  }

  @Test
  void snakeCaseNamesAndAnnotationOptions() {
    RowSchema s = RowSchema.of(Sample.class);
    ColumnDef entry = s.column("entryUuid").orElseThrow();
    assertThat(entry.sqlName()).isEqualTo("entry_uuid");
    assertThat(entry.ref()).isTrue();
    assertThat(entry.id()).isFalse();
    assertThat(s.column("sessionId").orElseThrow().id()).isTrue();

    ColumnDef tool = s.column("tool").orElseThrow();
    assertThat(tool.sqlName()).isEqualTo("tool");
    assertThat(tool.groupable()).isTrue();
    assertThat(tool.aggregations()).containsExactly(Aggregation.COUNT);
    assertThat(tool.description()).isEqualTo("tool name");

    ColumnDef body = s.column("body").orElseThrow();
    assertThat(body.hidden()).isTrue();
    assertThat(body.filterType()).isEqualTo(FilterType.TEXT);
    assertThat(s.column("tokens").orElseThrow().aggregations())
        .containsExactly(Aggregation.SUM, Aggregation.AVG, Aggregation.P95);
    assertThat(s.column("tokens").orElseThrow().groupable()).isFalse();
  }

  @Test
  void filtersSortabilityAndEnumValues() {
    RowSchema s = RowSchema.of(Sample.class);
    assertThat(s.column("turns").orElseThrow().filterType()).isEqualTo(FilterType.NUMBER);
    assertThat(s.column("start").orElseThrow().filterType()).isEqualTo(FilterType.DATE);
    assertThat(s.column("failed").orElseThrow().filterType()).isEqualTo(FilterType.MULTI);
    assertThat(s.column("raw").orElseThrow().filterType()).isEqualTo(FilterType.NONE);
    assertThat(s.column("raw").orElseThrow().sortable()).isFalse();
    assertThat(s.column("files").orElseThrow().sortable()).isFalse();
    assertThat(s.column("phase").orElseThrow().enumValues()).containsExactly("PLAN", "RUN");
    assertThat(s.column("phase").orElseThrow().filterType()).isEqualTo(FilterType.MULTI);
  }

  @Test
  void schemaIsCachedPerClass() {
    assertThat(RowSchema.of(Sample.class)).isSameAs(RowSchema.of(Sample.class));
  }

  @SuppressWarnings("unchecked")
  @Test
  void nonRecordIsRejected() {
    Class<? extends Record> notRecord = (Class<? extends Record>) (Class<?>) String.class;
    assertThatThrownBy(() -> RowSchema.of(notRecord)).isInstanceOf(IllegalArgumentException.class);
  }

  private static ColumnKind kindOf(RowSchema s, String name) {
    return s.column(name).orElseThrow().kind();
  }

  @Test
  void jsonIsExactAndByteStable() {
    String expected =
        "{\"sessionId\":\"sess-1\",\"entryUuid\":\"uuid-1\",\"tool\":\"Bash\","
            + "\"body\":\"body, \\\"quoted\\\"\",\"turns\":3,\"tokens\":10,\"ratio\":0.5,"
            + "\"failed\":true,\"start\":\"2026-01-02T03:04:05Z\",\"elapsed\":1500,"
            + "\"phase\":\"RUN\",\"raw\":{\"k\":1},\"files\":[\"a.txt\",\"b.txt\"]}";
    assertThat(RowJson.toJson(SAMPLE)).isEqualTo(expected);
    assertThat(RowJson.toJson(SAMPLE)).isEqualTo(RowJson.toJson(SAMPLE));
  }

  @Test
  void nullsAndNonFiniteDoublesBecomeJsonNull() {
    Sample nulls =
        new Sample(
            "s", "u", null, null, 0, 0L, Double.NaN, false, null, null, null, null, List.of());
    assertThat(RowJson.toJson(nulls))
        .isEqualTo(
            "{\"sessionId\":\"s\",\"entryUuid\":\"u\",\"tool\":null,\"body\":null,\"turns\":0,"
                + "\"tokens\":0,\"ratio\":null,\"failed\":false,\"start\":null,\"elapsed\":null,"
                + "\"phase\":null,\"raw\":null,\"files\":[]}");
  }

  @Test
  void csvHeaderAndQuoting() {
    RowSchema s = RowSchema.of(Sample.class);
    assertThat(RowCsv.header(s))
        .isEqualTo(
            "session_id,entry_uuid,tool,body,turns,tokens,ratio,failed,start,elapsed,phase,raw,files\n");
    assertThat(RowCsv.line(s, SAMPLE))
        .isEqualTo(
            "sess-1,uuid-1,Bash,\"body, \"\"quoted\"\"\",3,10,0.5,true,"
                + "2026-01-02T03:04:05Z,1500,RUN,\"{\"\"k\"\":1}\",a.txt;b.txt\n");
  }
}
