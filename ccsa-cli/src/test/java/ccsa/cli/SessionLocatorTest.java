package ccsa.cli;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.session.Session;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One project with several sessions: each session is read alone. */
class SessionLocatorTest {

  @TempDir Path config;
  private Path project;

  @BeforeEach
  void writeProject() throws IOException {
    project = Files.createDirectories(config.resolve("projects").resolve("-work-demo"));
    Files.writeString(project.resolve("s1.jsonl"), prompt("s1", "p1") + bash("s1", "c1", "p1"));
    // s2 resumes s1: its file starts with copies of the entries of s1.
    Files.writeString(
        project.resolve("s2.jsonl"),
        prompt("s1", "p1") + bash("s1", "c1", "p1") + bash("s2", "c2", "c1"));
    Files.writeString(project.resolve("s3.jsonl"), prompt("s3", "p3") + bash("s3", "c3", "p3"));
    Path subagents = Files.createDirectories(project.resolve("s1").resolve("subagents"));
    Files.writeString(subagents.resolve("agent-a.jsonl"), bash("s1", "sub", null));
  }

  private static String prompt(String session, String uuid) {
    return """
        {"type":"user","uuid":"%s","sessionId":"%s","cwd":"/w","timestamp":"2026-01-01T10:00:00Z","version":"2.0.1","message":{"role":"user","content":"hi"}}
        """
        .formatted(uuid, session);
  }

  private static String bash(String session, String uuid, String parent) {
    return """
        {"type":"assistant","uuid":"%s","parentUuid":%s,"sessionId":"%s","cwd":"/w","timestamp":"2026-01-01T10:00:01Z","version":"2.0.1","message":{"role":"assistant","id":"m-%s","model":"x","content":[{"type":"tool_use","id":"t-%s","name":"Bash","input":{"command":"ls"}}],"usage":{"input_tokens":1,"output_tokens":1}}}
        """
        .formatted(uuid, parent == null ? "null" : '"' + parent + '"', session, uuid, uuid);
  }

  private List<String> callsOf(String id) throws Exception {
    Session s = SessionLocator.load(SessionLocator.find(config, id));
    return ToolCalls.pair(s).stream().map(ToolCall::toolUseId).sorted().toList();
  }

  @Test
  void aSessionHoldsOnlyItsOwnCallsAndThoseOfItsSubagents() throws Exception {
    assertThat(callsOf("s1")).containsExactly("t-c1", "t-sub");
    assertThat(callsOf("s3")).containsExactly("t-c3");
  }

  @Test
  void aResumedSessionIsReadFromItsOwnFile() throws Exception {
    assertThat(callsOf("s2")).containsExactly("t-c1", "t-c2");
    Session s = SessionLocator.load(SessionLocator.find(config, "s2"));
    assertThat(s.resumed()).isTrue();
    assertThat(s.parentSessionId()).isEqualTo("s1");
  }

  @Test
  void theFilesOfTheProjectAreReadOnceEach() throws IOException {
    List<Path> read = new ArrayList<>();
    for (SessionLocator.Located l : SessionLocator.list(config, null)) {
      read.addAll(SessionLocator.filesOf(l));
    }
    assertThat(read)
        .containsExactlyInAnyOrder(
            project.resolve("s1.jsonl"),
            project.resolve("s1").resolve("subagents").resolve("agent-a.jsonl"),
            project.resolve("s2.jsonl"),
            project.resolve("s3.jsonl"));
  }

  @Test
  void patternsTestCountsTheCallsOfEachSessionOnce() {
    PrintStream original = System.out;
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    System.setOut(new PrintStream(buf, true, StandardCharsets.UTF_8));
    try {
      assertThat(Main.run("patterns", "test", "Bash(*)", "--config-dir", config.toString()))
          .isZero();
    } finally {
      System.setOut(original);
    }
    assertThat(buf.toString(StandardCharsets.UTF_8))
        .contains("sessions: 3")
        .contains("matches: 5 of 5 calls");
  }
}
