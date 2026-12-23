package ccsa.core.session;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.fixtures.Corpus;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionAssemblerTest {

  private static final String RESUMED_PARENT = "11111111-0000-4000-8000-000000000001";
  private static final String RESUMED = "11111111-0000-4000-8000-000000000002";
  private static final String FORKED = "22222222-0000-4000-8000-000000000002";

  /** Every {@code .jsonl} under a fixture, parsed. */
  private static List<SourceFile> filesOf(String fixture) throws IOException {
    List<SourceFile> out = new ArrayList<>();
    for (Path p : jsonl(Corpus.path(fixture))) {
      out.add(SourceFile.read(p));
    }
    return out;
  }

  private static List<Path> jsonl(Path root) throws IOException {
    try (Stream<Path> s = Files.walk(root)) {
      return s.filter(p -> p.toString().endsWith(".jsonl")).sorted().toList();
    }
  }

  private static Path mainFileOf(String fixture, String sessionId) throws IOException {
    return jsonl(Corpus.path(fixture)).stream()
        .filter(p -> p.getFileName().toString().equals(sessionId + ".jsonl"))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void resumedSessionHasItsPredecessorAsParentAndNoDuplicateUuids() throws IOException {
    List<SourceFile> files = filesOf("syn-resumed");

    Session resumed = SessionAssembler.assemble(RESUMED, files);
    assertThat(resumed.resumed()).isTrue();
    assertThat(resumed.parentSessionId()).isEqualTo(RESUMED_PARENT);
    assertThat(uuids(resumed)).doesNotHaveDuplicates();
    assertThat(uuids(resumed)).containsExactlyInAnyOrder("r-u1", "r-a1", "r-u2", "r-u3", "r-a2");
    assertThat(resumed.mainChain()).containsExactly("r-u1", "r-a1", "r-u3", "r-a2");

    Session predecessor = SessionAssembler.assemble(RESUMED_PARENT, files);
    assertThat(predecessor.resumed()).isFalse();
    assertThat(predecessor.parentSessionId()).isNull();
  }

  @Test
  void forkedSessionKeepsBothBranchesAndMarksTheForkPoint() throws IOException {
    Session fork = SessionAssembler.assemble(FORKED, filesOf("syn-forked"));

    assertThat(uuids(fork)).contains("f-u2", "f-u3");
    assertThat(uuids(fork)).doesNotHaveDuplicates();
    SessionEntry forkPoint =
        fork.entries().stream()
            .filter(se -> "f-a1".equals(se.entry().uuid()))
            .findFirst()
            .orElseThrow();
    assertThat(forkPoint.forkPoint()).isTrue();
    assertThat(fork.mainChain()).endsWith("f-u3", "f-a3");
    assertThat(fork.mainChain()).doesNotContain("f-u2");
  }

  @Test
  void subagentsAreTaggedAndLinkedToTheToolUseThatStartedThem() throws IOException {
    String sessionId = "1159a48f-75ac-4887-8711-ea48cec27562";
    String fixture = "real-07-1159a48f";
    Session s = SessionAssembler.assemble(sessionId, filesOf(fixture));

    long subagentFiles;
    try (Stream<Path> files = Files.walk(Corpus.path(fixture))) {
      subagentFiles =
          files
              .filter(p -> p.toString().endsWith(".jsonl") && p.toString().contains("/subagents/"))
              .count();
    }
    assertThat(s.agents()).hasSize((int) subagentFiles).isNotEmpty();
    for (Agent a : s.agents().values()) {
      assertThat(a.parentToolUseId())
          .as("agent %s linked to its tool_use", a.agentId())
          .isNotNull();
      assertThat(a.entryCount()).isPositive();
    }
    for (SessionEntry se : s.entries()) {
      if (se.agentId() != null && se.entry().uuid() != null) {
        assertThat(se.entry().header().isSidechain()).isTrue();
        assertThat(se.onMainChain()).isFalse();
      }
    }
    assertThat(mainFileOf(fixture, sessionId)).isNotNull();
  }

  @Test
  void everyCorpusSessionHasNoDuplicateUuidsAndIsIndependentOfInputOrder() throws IOException {
    for (String fixture : Corpus.fixtures()) {
      List<SourceFile> files = filesOf(fixture);
      for (SourceFile f : files) {
        String name = f.path().getFileName().toString();
        if (!name.endsWith(".jsonl")
            || f.path().getParent().getFileName().toString().equals("subagents")) {
          continue;
        }
        String sessionId = name.substring(0, name.length() - ".jsonl".length());
        Session a = SessionAssembler.assemble(sessionId, files);
        List<SourceFile> reversed = new ArrayList<>(files);
        Collections.reverse(reversed);
        Session b = SessionAssembler.assemble(sessionId, reversed);
        assertThat(uuids(a)).as("%s/%s", fixture, sessionId).doesNotHaveDuplicates();
        assertThat(b).as("%s/%s", fixture, sessionId).isEqualTo(a);
      }
    }
  }

  /** The uuids of all entries that have one, in tree order. */
  private static List<String> uuids(Session s) {
    Set<String> seen = new HashSet<>();
    List<String> out = new ArrayList<>();
    for (SessionEntry se : s.entries()) {
      String u = se.entry().uuid();
      if (u != null) {
        out.add(u);
        seen.add(u);
      }
    }
    assertThat(seen).hasSize(out.size());
    return out;
  }

  @Test
  void resumedPredecessorIsFoundThroughTheResolverWhenItsFileIsAbsent(@TempDir Path dir)
      throws IOException {
    String predecessor = "33333333-0000-4000-8000-000000000001";
    String resumed = "33333333-0000-4000-8000-000000000002";
    // The resumed file names no foreign session: its first entry's parent is in the predecessor.
    Path main = dir.resolve(resumed + ".jsonl");
    Files.writeString(
        main,
        line("c-u1", "gone-1", resumed, "user", "2026-01-02T10:00:00.000Z")
            + line("c-a1", "c-u1", resumed, "assistant", "2026-01-02T10:01:00.000Z"));
    Path other = dir.resolve(predecessor + ".jsonl");
    Files.writeString(other, line("gone-1", null, predecessor, "user", "2026-01-01T10:00:00.000Z"));
    List<SourceFile> files = List.of(SourceFile.read(main));

    Session without = SessionAssembler.assemble(resumed, files);
    assertThat(without.resumed()).isFalse();
    assertThat(without.parentSessionId()).isNull();

    PredecessorResolver resolver = PredecessorResolver.inMemory(List.of(SourceFile.read(other)));
    Session with = SessionAssembler.assemble(resumed, files, resolver);
    assertThat(with.resumed()).isTrue();
    assertThat(with.parentSessionId()).isEqualTo(predecessor);
    assertThat(uuids(with)).containsExactlyInAnyOrder("c-u1", "c-a1");
  }

  @Test
  void forkThatCopiesItsParentsPrefixIsReportedAsResumedFromTheParent(@TempDir Path dir)
      throws IOException {
    String parent = "44444444-0000-4000-8000-000000000001";
    String fork = "44444444-0000-4000-8000-000000000002";
    // The fork file copies the parent's first entry with the parent's sessionId, then diverges.
    Path forkFile = dir.resolve(fork + ".jsonl");
    Files.writeString(
        forkFile,
        line("p-u1", null, parent, "user", "2026-01-02T10:00:00.000Z")
            + line("p-a1", "p-u1", parent, "assistant", "2026-01-02T10:01:00.000Z")
            + line("k-u2", "p-a1", fork, "user", "2026-01-02T10:05:00.000Z"));
    Path parentFile = dir.resolve(parent + ".jsonl");
    Files.writeString(
        parentFile,
        line("p-u1", null, parent, "user", "2026-01-02T10:00:00.000Z")
            + line("p-a1", "p-u1", parent, "assistant", "2026-01-02T10:01:00.000Z"));

    Session s = SessionAssembler.assemble(fork, List.of(SourceFile.read(forkFile)));

    assertThat(s.resumed()).isTrue();
    assertThat(s.parentSessionId()).isEqualTo(parent);
    assertThat(uuids(s)).containsExactlyInAnyOrder("p-u1", "p-a1", "k-u2");
    assertThat(uuids(s)).doesNotHaveDuplicates();
  }

  @Test
  void derivedFromForkNamesTheParentUnlessAClearFollows(@TempDir Path dir) throws IOException {
    String sid = "55555555-0000-4000-8000-000000000002";
    String fork = "{\"id\":\"p\",\"via\":\"fork\"}";
    Path file = dir.resolve(sid + ".jsonl");

    Files.writeString(file, derivedFrom(sid, fork));
    Session forked = SessionAssembler.assemble(sid, List.of(SourceFile.read(file)));
    assertThat(forked.resumed()).isTrue();
    assertThat(forked.parentSessionId()).isEqualTo("p");

    Files.writeString(file, derivedFrom(sid, fork + ",{\"id\":\"q\",\"via\":\"clear\"}"));
    Session cleared = SessionAssembler.assemble(sid, List.of(SourceFile.read(file)));
    assertThat(cleared.resumed()).isFalse();
    assertThat(cleared.parentSessionId()).isNull();
  }

  @Test
  void resumeHookAndContinuedInAreReadFromTheSessionsOwnEntries(@TempDir Path dir)
      throws IOException {
    String sid = "66666666-0000-4000-8000-000000000001";
    Path file = dir.resolve(sid + ".jsonl");
    Files.writeString(
        file,
        "{\"type\":\"attachment\",\"uuid\":\"h1\",\"sessionId\":\""
            + sid
            + "\",\"attachment\":{\"hookName\":\"SessionStart:resume\"}}\n"
            + "{\"type\":\"continued-in\",\"sessionId\":\""
            + sid
            + "\",\"continuedInSessionId\":\"next\"}\n");

    Session s = SessionAssembler.assemble(sid, List.of(SourceFile.read(file)));

    assertThat(s.resumed()).isTrue();
    assertThat(s.parentSessionId()).isNull();
    assertThat(s.continuedInSessionId()).isEqualTo("next");
  }

  private static String derivedFrom(String sid, String sessions) {
    return "{\"type\":\"derived-from\",\"sessionId\":\""
        + sid
        + "\",\"sessions\":["
        + sessions
        + "]}\n";
  }

  private static String line(String uuid, String parent, String sid, String type, String ts) {
    return "{\"parentUuid\": "
        + (parent == null ? "null" : "\"" + parent + "\"")
        + ", \"isSidechain\": false, \"userType\": \"external\", \"cwd\": \"/home/user/proj\","
        + " \"sessionId\": \""
        + sid
        + "\", \"version\": \"2.1.354\", \"gitBranch\": \"main\","
        + " \"type\": \""
        + type
        + "\", \"message\": {\"role\": \""
        + type
        + "\", \"content\": \"x\"}, \"uuid\": \""
        + uuid
        + "\", \"timestamp\": \""
        + ts
        + "\"}\n";
  }
}
