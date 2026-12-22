package ccsa.core.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class EntryParserTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final SourcePos POS = new SourcePos(Path.of("s.jsonl"), 7, 1234, 99);

  private static Entry parse(String json) throws Exception {
    ObjectNode raw = (ObjectNode) MAPPER.readTree(json);
    return EntryParser.parse(raw, POS);
  }

  /** Exhaustive switch with no default: adding a variant breaks compilation here. */
  private static String kind(Entry e) {
    return switch (e) {
      case UserEntry u -> "user";
      case AssistantEntry a -> "assistant";
      case SystemEntry s -> "system";
      case SummaryEntry s -> "summary";
      case UnknownEntry u -> "unknown";
    };
  }

  /** Exhaustive over the content blocks, same idea. */
  private static String blockKind(ContentBlock b) {
    return switch (b) {
      case TextBlock t -> "text";
      case ThinkingBlock t -> "thinking";
      case ToolUseBlock t -> "tool_use";
      case ToolResultBlock t -> "tool_result";
      case ImageBlock t -> "image";
      case UnknownBlock t -> "unknown";
    };
  }

  @Test
  void userEntryWithPlainStringContentMapsHeaderAndText() throws Exception {
    String json =
        """
        {"type":"user","uuid":"u1","parentUuid":null,"sessionId":"sess-1",
         "timestamp":"2026-01-02T03:04:05Z","cwd":"/home/user/p","gitBranch":"main",
         "version":"2.1.0","isSidechain":false,
         "message":{"role":"user","content":"fix the bug"}}
        """;
    Entry e = parse(json);

    assertThat(e).isInstanceOf(UserEntry.class);
    assertThat(kind(e)).isEqualTo("user");
    assertThat(e.uuid()).isEqualTo("u1");
    assertThat(e.parentUuid()).isNull();
    assertThat(e.sessionId()).isEqualTo("sess-1");
    assertThat(e.timestamp()).isEqualTo(Instant.parse("2026-01-02T03:04:05Z"));
    assertThat(e.pos()).isEqualTo(POS);
    assertThat(e.header().cwd()).isEqualTo("/home/user/p");
    assertThat(e.header().gitBranch()).isEqualTo("main");
    assertThat(e.header().version()).isEqualTo("2.1.0");
    assertThat(e.header().isSidechain()).isFalse();

    UserEntry u = (UserEntry) e;
    assertThat(u.message().role()).isEqualTo("user");
    assertThat(u.message().content()).hasSize(1);
    assertThat(u.message().content().get(0)).isInstanceOf(TextBlock.class);
    assertThat(((TextBlock) u.message().content().get(0)).text()).isEqualTo("fix the bug");
    assertThat(u.message().usage()).isEqualTo(TokenUsage.ZERO);
    assertThat(u.toolUseResult()).isNull();
  }

  @Test
  void assistantEntryMapsUsageAndEveryBlockType() throws Exception {
    String json =
        """
        {"type":"assistant","uuid":"a1","sessionId":"s","sidechain":true,
         "isSidechain":true,"agentId":"ag-9",
         "message":{"role":"assistant","id":"msg_01","model":"claude-x",
           "usage":{"input_tokens":10,"output_tokens":20,
                    "cache_read_input_tokens":300,"cache_creation_input_tokens":4000},
           "content":[
             {"type":"thinking","thinking":"hmm"},
             {"type":"text","text":"ok"},
             {"type":"tool_use","id":"toolu_1","name":"mcp__srv__tool","input":{"a":1}},
             {"type":"image","source":{"type":"base64"}},
             {"type":"server_tool_use","id":"x"}
           ]}}
        """;
    Entry e = parse(json);

    assertThat(e).isInstanceOf(AssistantEntry.class);
    assertThat(e.header().isSidechain()).isTrue();
    assertThat(e.header().agentId()).isEqualTo("ag-9");
    AssistantEntry a = (AssistantEntry) e;
    assertThat(a.message().id()).isEqualTo("msg_01");
    assertThat(a.message().model()).isEqualTo("claude-x");
    assertThat(a.message().usage()).isEqualTo(new TokenUsage(10, 20, 300, 4000));

    List<ContentBlock> blocks = a.message().content();
    assertThat(blocks)
        .extracting(EntryParserTest::blockKind)
        .containsExactly("thinking", "text", "tool_use", "image", "unknown");
    assertThat(((ThinkingBlock) blocks.get(0)).thinking()).isEqualTo("hmm");
    ToolUseBlock tu = (ToolUseBlock) blocks.get(2);
    assertThat(tu.id()).isEqualTo("toolu_1");
    assertThat(tu.name()).isEqualTo("mcp__srv__tool");
    assertThat(tu.input().get("a").asInt()).isEqualTo(1);
    assertThat(((UnknownBlock) blocks.get(4)).type()).isEqualTo("server_tool_use");
  }

  @Test
  void toolResultBlockInUserEntryKeepsIsErrorAndToolUseResult() throws Exception {
    String json =
        """
        {"type":"user","uuid":"u2","sessionId":"s",
         "toolUseResult":{"stdout":"hi","stderr":""},
         "message":{"role":"user","content":[
           {"type":"tool_result","tool_use_id":"toolu_1","is_error":true,"content":"boom"}
         ]}}
        """;
    UserEntry u = (UserEntry) parse(json);

    assertThat(u.toolUseResult().get("stdout").asText()).isEqualTo("hi");
    ToolResultBlock r = (ToolResultBlock) u.message().content().get(0);
    assertThat(r.toolUseId()).isEqualTo("toolu_1");
    assertThat(r.isError()).isTrue();
    assertThat(r.content().asText()).isEqualTo("boom");
  }

  @Test
  void toolResultWithoutIsErrorDefaultsToFalse() throws Exception {
    UserEntry u =
        (UserEntry)
            parse(
                "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\","
                    + "\"tool_use_id\":\"t\",\"content\":[{\"type\":\"text\",\"text\":\"x\"}]}]}}");
    ToolResultBlock r = (ToolResultBlock) u.message().content().get(0);
    assertThat(r.isError()).isFalse();
    assertThat(r.content().isArray()).isTrue();
  }

  @Test
  void systemCompactBoundaryMapsSubtypeAndMetadata() throws Exception {
    Entry e =
        parse(
            """
            {"type":"system","subtype":"compact_boundary","uuid":"c1","sessionId":"s",
             "compactMetadata":{"trigger":"auto","preTokens":180000}}
            """);
    assertThat(e).isInstanceOf(SystemEntry.class);
    SystemEntry s = (SystemEntry) e;
    assertThat(s.subtype()).isEqualTo("compact_boundary");
    assertThat(s.compactMetadata().get("preTokens").asLong()).isEqualTo(180000);
  }

  @Test
  void summaryEntryMapsSummaryAndLeafUuid() throws Exception {
    Entry e = parse("{\"type\":\"summary\",\"summary\":\"Fixed the parser\",\"leafUuid\":\"l-1\"}");
    assertThat(e).isInstanceOf(SummaryEntry.class);
    assertThat(kind(e)).isEqualTo("summary");
    SummaryEntry s = (SummaryEntry) e;
    assertThat(s.summary()).isEqualTo("Fixed the parser");
    assertThat(s.leafUuid()).isEqualTo("l-1");
    assertThat(s.uuid()).isNull();
  }

  @Test
  void unknownTypeIsKeptAsUnknownEntryWithItsTypeString() throws Exception {
    String json = "{\"type\":\"file-history-snapshot\",\"messageId\":\"m\",\"snapshot\":{}}";
    Entry e = parse(json);
    assertThat(e).isInstanceOf(UnknownEntry.class);
    assertThat(kind(e)).isEqualTo("unknown");
    assertThat(e.header().type()).isEqualTo("file-history-snapshot");
  }

  @Test
  void entryWithoutTypeIsUnknownWithNullType() throws Exception {
    Entry e = parse("{\"uuid\":\"x\"}");
    assertThat(e).isInstanceOf(UnknownEntry.class);
    assertThat(e.header().type()).isNull();
  }

  @Test
  void rawObjectIsPreservedIncludingUnmappedFields() throws Exception {
    String json =
        "{\"type\":\"assistant\",\"uuid\":\"a\",\"requestId\":\"req_9\","
            + "\"message\":{\"content\":[{\"type\":\"text\",\"text\":\"t\",\"extra\":42}]}}";
    ObjectNode original = (ObjectNode) MAPPER.readTree(json);
    Entry e = EntryParser.parse(original, POS);

    assertThat(e.raw()).isEqualTo(original);
    assertThat(e.raw().get("requestId").asText()).isEqualTo("req_9");
    ContentBlock b = ((AssistantEntry) e).message().content().get(0);
    assertThat(b.raw().get("extra").asInt()).isEqualTo(42);
  }

  @Test
  void missingTimestampOrBadTimestampGivesNullNotFailure() throws Exception {
    assertThat(parse("{\"type\":\"summary\"}").timestamp()).isNull();
    assertThat(parse("{\"type\":\"summary\",\"timestamp\":\"yesterday\"}").timestamp()).isNull();
  }

  @Test
  void nonObjectContentElementBecomesUnknownBlockWithValue() throws Exception {
    AssistantEntry a =
        (AssistantEntry)
            parse("{\"type\":\"assistant\",\"message\":{\"content\":[\"stray string\"]}}");
    ContentBlock b = a.message().content().get(0);
    assertThat(b).isInstanceOf(UnknownBlock.class);
    assertThat(b.raw().get("value").asText()).isEqualTo("stray string");
  }

  @Test
  void nonObjectContentElementsRoundTripExactly() throws Exception {
    String line =
        "{\"type\":\"assistant\",\"message\":{\"content\":"
            + "[\"stray string\",42,null,true,[1,2],{\"value\":7}]}}";
    ObjectNode src = (ObjectNode) MAPPER.readTree(line);
    Entry e = parse(line);
    ObjectNode out = e.toJson();
    assertThat(out).isEqualTo(src);
    // The object that merely has a "value" key is not treated as a wrapper.
    assertThat(((UnknownBlock) ((AssistantEntry) e).message().content().get(5)).wrapped())
        .isFalse();
    assertThat(((UnknownBlock) ((AssistantEntry) e).message().content().get(0)).wrapped()).isTrue();
  }

  @Test
  void usageDefaultsToZeroWhenFieldsMissing() throws Exception {
    AssistantEntry a =
        (AssistantEntry)
            parse("{\"type\":\"assistant\",\"message\":{\"usage\":{\"input_tokens\":5}}}");
    assertThat(a.message().usage()).isEqualTo(new TokenUsage(5, 0, 0, 0));
  }
}
