package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TodoFileReaderTest {

  @TempDir Path configDir;

  @Test
  void missingTodosDirYieldsNoFiles() throws IOException {
    assertThat(TodoFileReader.read(configDir)).isEmpty();
  }

  @Test
  void readsMainAndSubagentFilesAndSkipsOtherNames() throws IOException {
    Path todos = Files.createDirectories(configDir.resolve("todos"));
    Files.writeString(
        todos.resolve("s1-agent-s1.json"), "[{\"content\":\"a\",\"status\":\"pending\"}]");
    Files.writeString(todos.resolve("s1-agent-ag9.json"), "[]");
    Files.writeString(todos.resolve("notes.txt"), "not a todo file");
    Files.writeString(todos.resolve("bad-name.json"), "[]");

    List<TodoFile> files = TodoFileReader.read(configDir);

    assertThat(files).hasSize(2);
    TodoFile main = files.stream().filter(f -> f.agentId() == null).findFirst().orElseThrow();
    assertThat(main.sessionId()).isEqualTo("s1");
    assertThat(main.content()).contains("\"pending\"");
    assertThat(main.path()).endsWith("s1-agent-s1.json");
    assertThat(main.mtime()).isNotNull();
    TodoFile sub = files.stream().filter(f -> "ag9".equals(f.agentId())).findFirst().orElseThrow();
    assertThat(sub.sessionId()).isEqualTo("s1");
    assertThat(sub.content()).isEqualTo("[]");
  }

  @Test
  void contentIsReadAsUtf8() throws IOException {
    Path todos = Files.createDirectories(configDir.resolve("todos"));
    Files.write(
        todos.resolve("s2-agent-s2.json"),
        "[{\"content\":\"café\",\"status\":\"completed\"}]".getBytes(StandardCharsets.UTF_8));

    assertThat(TodoFileReader.read(configDir).get(0).content()).contains("café");
  }
}
