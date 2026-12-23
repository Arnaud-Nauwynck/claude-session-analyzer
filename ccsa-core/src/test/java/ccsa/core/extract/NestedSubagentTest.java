package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SourceFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NestedSubagentTest {

  @TempDir Path dir;

  private static String head(String uuid, String parent, String agent, String type, int minute) {
    return "{\"uuid\":\""
        + uuid
        + "\",\"parentUuid\":"
        + (parent == null ? "null" : "\"" + parent + "\"")
        + ",\"sessionId\":\"s1\",\"cwd\":\"/w\",\"type\":\""
        + type
        + "\",\"timestamp\":\"2026-01-01T10:0"
        + minute
        + ":00.000Z\""
        + (agent == null ? "" : ",\"isSidechain\":true,\"agentId\":\"" + agent + "\"");
  }

  private static String spawn(String uuid, String parent, String agent, String id, int minute) {
    return head(uuid, parent, agent, "assistant", minute)
        + ",\"message\":{\"id\":\"m"
        + id
        + "\",\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\",\"id\":\""
        + id
        + "\",\"name\":\"Task\",\"input\":{\"prompt\":\"go\"}}]}}";
  }

  private static String done(
      String uuid, String parent, String agent, String id, String child, int minute) {
    return head(uuid, parent, agent, "user", minute)
        + ",\"message\":{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\""
        + id
        + "\",\"content\":\"ok\"}]},\"toolUseResult\":{\"agentId\":\""
        + child
        + "\"}}";
  }

  private static String prompt(String uuid, String agent, int minute) {
    return head(uuid, null, agent, "user", minute)
        + ",\"message\":{\"role\":\"user\",\"content\":\"go\"}}";
  }

  @Test
  void aSubagentOfASubagentHasDepthTwo() throws IOException {
    Path main = dir.resolve("s1.jsonl");
    Files.write(
        main, List.of(spawn("a1", null, null, "t1", 1), done("u1", "a1", null, "t1", "aaa", 5)));
    Path sub = Files.createDirectories(dir.resolve("s1/subagents"));
    Path aaa = sub.resolve("agent-aaa.jsonl");
    Files.write(
        aaa,
        List.of(
            prompt("p1", "aaa", 1),
            spawn("a2", "p1", "aaa", "t2", 2),
            done("u2", "a2", "aaa", "t2", "bbb", 4)));
    Path bbb = sub.resolve("agent-bbb.jsonl");
    Files.write(bbb, List.of(prompt("p2", "bbb", 3)));
    Session s =
        SessionAssembler.assemble(
            "s1",
            new ArrayList<>(
                List.of(SourceFile.read(main), SourceFile.read(aaa), SourceFile.read(bbb))));

    List<SubagentRow> rows = new SubagentTreeExtractor().extract(s, GoldenHarness.CTX).toList();

    assertThat(rows).extracting(SubagentRow::path).containsExactly("aaa", "aaa/bbb");
    assertThat(rows).extracting(SubagentRow::depth).containsExactly(1, 2);
    assertThat(rows.get(1).parentAgentId()).isEqualTo("aaa");
    assertThat(rows.get(1).parentToolUseId()).isEqualTo("t2");
  }
}
