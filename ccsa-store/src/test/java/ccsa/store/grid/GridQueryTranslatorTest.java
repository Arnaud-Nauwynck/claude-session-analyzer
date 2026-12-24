package ccsa.store.grid;

import static ccsa.core.schema.Aggregation.AVG;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ccsa.core.extract.ToolCallRow;
import ccsa.store.grid.GridRequest.Filter;
import ccsa.store.grid.GridRequest.SortItem;
import java.util.List;
import java.util.Map;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;

class GridQueryTranslatorTest {

  /** Renders only; no connection is needed for the snapshots. */
  private static final DSLContext H2 = DSL.using(SQLDialect.H2);

  private final GridQueryTranslator tools =
      GridQueryTranslator.of(H2, ToolCallRow.class, "tool_call", List.of("id"));

  private static Filter text(String type, String value) {
    return new Filter("text", type, value, null, null, null, null, null, null);
  }

  @Test
  void rendersFilterSortAndPageOverWhitelistedColumnsOnly() {
    GridRequest request =
        new GridRequest(
            20,
            40,
            List.of(new SortItem("tool", "desc"), new SortItem("ts", "asc")),
            Map.of("tool", text("startsWith", "mcp__")),
            null);

    String sql = H2.renderInlined(tools.translate(request).rows());

    assertThat(sql)
        .isEqualTo(
            // Select list in RowSchema (component) order, then the filter, the sort with the key
            // tie-break, and the page.
            "select \"TOOL_CALL\".\"TOOL_USE_ID\" \"toolUseId\", \"TOOL_CALL\".\"SESSION_ID\" \"sessionId\", "
                + "\"TOOL_CALL\".\"AGENT_ID\" \"agentId\", \"TOOL_CALL\".\"ENTRY_UUID\" \"entryUuid\", "
                + "\"TOOL_CALL\".\"PROMPT_UUID\" \"promptUuid\", \"TOOL_CALL\".\"ASSISTANT_MESSAGE_ID\" \"assistantMessageId\", "
                + "\"TOOL_CALL\".\"TOOL\" \"tool\", \"TOOL_CALL\".\"INPUT_DIGEST\" \"inputDigest\", "
                + "\"TOOL_CALL\".\"INPUT\" \"input\", \"TOOL_CALL\".\"STATUS\" \"status\", "
                + "\"TOOL_CALL\".\"IS_ERROR\" \"isError\", \"TOOL_CALL\".\"RESULT_BYTES\" \"resultBytes\", "
                + "\"TOOL_CALL\".\"ERROR_HEAD\" \"errorHead\", \"TOOL_CALL\".\"LATENCY_MS\" \"latencyMs\", "
                + "\"TOOL_CALL\".\"TS\" \"ts\", \"TOOL_CALL\".\"CONTENT_FORMAT\" \"contentFormat\", "
                + "\"TOOL_CALL\".\"RESULT_TRUNCATED\" \"resultTruncated\", \"TOOL_CALL\".\"RESULT_FILE\" \"resultFile\", "
                + "\"TOOL_CALL\".\"RESULT_BYTE_OFFSET\" \"resultByteOffset\", "
                + "\"TOOL_CALL\".\"RESULT_BYTE_LENGTH\" \"resultByteLength\", \"TOOL_CALL\".\"FILE_PATH\" \"filePath\", "
                + "\"TOOL_CALL\".\"REPO_RELATIVE_PATH\" \"repoRelativePath\" "
                + "from \"TOOL_CALL\" "
                + "where lower(coalesce(cast(\"TOOL_CALL\".\"TOOL\" as varchar), '')) like 'mcp\\_\\_%' escape '\\' "
                + "order by \"TOOL_CALL\".\"TOOL\" desc nulls last, \"TOOL_CALL\".\"TS\" asc nulls last, "
                + "\"TOOL_CALL\".\"ID\" asc nulls last "
                + "offset 20 rows fetch next 20 rows only");
  }

  @Test
  void rejectsColumnIdsThatAreNotInTheSchema() {
    String hostile = "tool\"; DROP TABLE tool_call; --";
    GridRequest request = new GridRequest(0, 10, null, Map.of(hostile, text("equals", "x")), null);

    assertThatThrownBy(() -> tools.translate(request))
        .isInstanceOf(BadGridRequestException.class)
        .hasMessageContaining("unknown column");
  }

  @Test
  void rejectsHostileSortAndGroupColumns() {
    assertThatThrownBy(
            () ->
                tools.translate(
                    new GridRequest(
                        0, 10, List.of(new SortItem("1; drop table x", "asc")), null, null)))
        .isInstanceOf(BadGridRequestException.class);
    assertThatThrownBy(
            () -> tools.translate(new GridRequest(0, 10, null, null, List.of("tool) --"))))
        .isInstanceOf(BadGridRequestException.class);
  }

  @Test
  void hostileFilterValuesAreBoundNotInlined() {
    String hostile = "x' OR '1'='1 \u00e9\u4e2d\u00e9 \\ %_";
    GridRequest request =
        new GridRequest(0, 10, null, Map.of("tool", text("contains", hostile)), null);

    var query = tools.translate(request).rows();
    String sql = H2.render(query);

    assertThat(sql).doesNotContain("OR '1'");
    assertThat(sql).doesNotContain("\u4e2d");
    assertThat(query.getBindValues())
        .contains("%" + GridQueryTranslator.escapeLike(hostile.toLowerCase()) + "%");
  }

  @Test
  void unknownOperatorsAndTypesAreRejected() {
    assertThatThrownBy(
            () ->
                tools.translate(
                    new GridRequest(0, 10, null, Map.of("tool", text("sounds like", "x")), null)))
        .isInstanceOf(BadGridRequestException.class);
    assertThatThrownBy(
            () ->
                tools.translate(
                    new GridRequest(
                        0,
                        10,
                        null,
                        Map.of(
                            "tool",
                            new Filter("bogus", "equals", "x", null, null, null, null, null, null)),
                        null)))
        .isInstanceOf(BadGridRequestException.class);
  }

  @Test
  void jsonColumnsCannotBeFilteredOrSorted() {
    assertThatThrownBy(
            () ->
                tools.translate(
                    new GridRequest(0, 10, null, Map.of("input", text("contains", "x")), null)))
        .isInstanceOf(BadGridRequestException.class)
        .hasMessageContaining("cannot be filtered");
    assertThatThrownBy(
            () ->
                tools.translate(
                    new GridRequest(0, 10, List.of(new SortItem("input", "asc")), null, null)))
        .isInstanceOf(BadGridRequestException.class)
        .hasMessageContaining("cannot sort");
  }

  @Test
  void groupByMustUseGroupableColumnsAndNoDuplicates() {
    assertThatThrownBy(() -> tools.translate(new GridRequest(0, 10, null, null, List.of("input"))))
        .isInstanceOf(BadGridRequestException.class)
        .hasMessageContaining("not groupable");
    assertThatThrownBy(
            () -> tools.translate(new GridRequest(0, 10, null, null, List.of("tool", "tool"))))
        .isInstanceOf(BadGridRequestException.class);
  }

  @Test
  void groupByAcceptsToolStatusAndSession() {
    for (String col : List.of("tool", "status", "sessionId")) {
      assertThat(
              H2.renderInlined(
                  tools.translate(new GridRequest(0, 10, null, null, List.of(col))).rows()))
          .contains("group by");
    }
  }

  @Test
  void pagingIsValidated() {
    assertThatThrownBy(() -> tools.translate(new GridRequest(10, 10, null, null, null)))
        .isInstanceOf(BadGridRequestException.class);
    assertThatThrownBy(() -> tools.translate(new GridRequest(-1, 10, null, null, null)))
        .isInstanceOf(BadGridRequestException.class);
    assertThatThrownBy(() -> tools.translate(new GridRequest(0, 1001, null, null, null)))
        .isInstanceOf(BadGridRequestException.class);
  }

  @Test
  void regexFilterIsGuarded() {
    assertThatThrownBy(
            () ->
                tools.translate(
                    new GridRequest(0, 10, null, Map.of("tool", text("regex", "(")), null)))
        .isInstanceOf(BadGridRequestException.class)
        .hasMessageContaining("invalid regex");
    // Valid for java.util.regex, but it needs backtracking: RE2 rejects it.
    assertThatThrownBy(
            () ->
                tools.translate(
                    new GridRequest(0, 10, null, Map.of("tool", text("regex", "a(?=b)")), null)))
        .hasMessageContaining("RE2");
    String longPattern = "a".repeat(GridQueryTranslator.MAX_REGEX_LENGTH + 1);
    assertThatThrownBy(
            () ->
                tools.translate(
                    new GridRequest(0, 10, null, Map.of("tool", text("regex", longPattern)), null)))
        .isInstanceOf(BadGridRequestException.class)
        .hasMessageContaining("regex longer");
  }

  @Test
  void dateAndNumberFiltersNeedMatchingColumns() {
    assertThatThrownBy(
            () ->
                tools.translate(
                    new GridRequest(
                        0,
                        10,
                        null,
                        Map.of(
                            "tool",
                            new Filter("number", "equals", 3, null, null, null, null, null, null)),
                        null)))
        .isInstanceOf(BadGridRequestException.class)
        .hasMessageContaining("non-numeric");
    assertThatThrownBy(
            () ->
                tools.translate(
                    new GridRequest(
                        0,
                        10,
                        null,
                        Map.of(
                            "latencyMs",
                            new Filter(
                                "date",
                                "equals",
                                null,
                                null,
                                "not-a-date",
                                null,
                                null,
                                null,
                                null)),
                        null)))
        .isInstanceOf(BadGridRequestException.class);
  }

  @Test
  void groupedRequestRendersDeclaredAggregationsAndCount() {
    GridQueryTranslator probe =
        GridQueryTranslator.of(DSL.using(SQLDialect.H2), ProbeRow.class, "probe", List.of("id"));
    String sql =
        DSL.using(SQLDialect.H2)
            .renderInlined(
                probe
                    .translate(
                        new GridRequest(
                            0, 5, List.of(new SortItem("qty_sum", "desc")), null, List.of("grp")))
                    .rows());

    assertThat(sql)
        .contains("sum(")
        .contains("percentile_cont(0.95) within group")
        .contains("\"qty_p95\"")
        .contains("\"count\"")
        .contains("group by \"PROBE\".\"GRP\"");
  }

  @Test
  void aggregationOnNonNumericColumnIsRejectedAtConstruction() {
    GridColumn label =
        new GridColumn(
            "label",
            DSL.field(DSL.name("TOOL_CALL", "TOOL"), Object.class),
            ccsa.core.schema.ColumnKind.STRING,
            true,
            false,
            List.of(AVG));

    assertThatThrownBy(
            () ->
                new GridQueryTranslator(
                    DSL.using(SQLDialect.H2),
                    ToolCallRow.class,
                    "tool_call",
                    List.of("id"),
                    List.of(label)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("numeric");
  }

  @Test
  void countKeyIgnoresPagingAndSorting() {
    Map<String, Filter> filters = Map.of("tool", text("equals", "Read"));
    Object a = tools.countKey(new GridRequest(0, 100, null, filters, null));
    Object b =
        tools.countKey(
            new GridRequest(500, 600, List.of(new SortItem("ts", "asc")), filters, null));
    Object c = tools.countKey(new GridRequest(0, 100, null, Map.of(), null));

    assertThat(a).isEqualTo(b).isNotEqualTo(c);
  }
}
