package ccsa.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IndexerChunkTest {

  private static Indexer.SessionFiles session(String id) {
    return new Indexer.SessionFiles(id, "p", Path.of("/x/" + id + ".jsonl"), List.of(), Map.of());
  }

  private static List<Indexer.FileState> states(String id, long size) {
    Path p = Path.of("/x/" + id + ".jsonl");
    return List.of(new Indexer.FileState(p, id, null, size, null, "h", null));
  }

  @Test
  void chunksAreCutAtTheSessionLimit() {
    List<Indexer.SessionFiles> dirty = new ArrayList<>();
    Map<String, List<Indexer.FileState>> sizes = new HashMap<>();
    for (int i = 0; i < Indexer.CHUNK_MAX_SESSIONS * 2 + 1; i++) {
      String id = "s" + i;
      dirty.add(session(id));
      sizes.put(id, states(id, 1));
    }

    List<List<Indexer.SessionFiles>> chunks = Indexer.chunksOf(dirty, sizes);

    assertThat(chunks).hasSize(3);
    assertThat(chunks.get(0)).hasSize(Indexer.CHUNK_MAX_SESSIONS);
    assertThat(chunks.get(2)).hasSize(1);
    // Order is kept across chunks.
    assertThat(chunks.stream().flatMap(List::stream).map(Indexer.SessionFiles::sessionId))
        .containsExactlyElementsOf(dirty.stream().map(Indexer.SessionFiles::sessionId).toList());
  }

  @Test
  void chunksAreCutAtTheByteLimitAndAlwaysHoldOneSession() {
    List<Indexer.SessionFiles> dirty = List.of(session("big"), session("a"), session("b"));
    Map<String, List<Indexer.FileState>> sizes = new HashMap<>();
    sizes.put("big", states("big", Indexer.CHUNK_MAX_BYTES * 3));
    sizes.put("a", states("a", 10));
    sizes.put("b", states("b", 10));

    List<List<Indexer.SessionFiles>> chunks = Indexer.chunksOf(dirty, sizes);

    // The oversized session gets a chunk of its own; the two small ones share the next.
    assertThat(chunks).hasSize(2);
    assertThat(chunks.get(0)).extracting(Indexer.SessionFiles::sessionId).containsExactly("big");
    assertThat(chunks.get(1)).extracting(Indexer.SessionFiles::sessionId).containsExactly("a", "b");
  }

  @Test
  void noDirtySessionsGiveNoChunks() {
    assertThat(Indexer.chunksOf(List.of(), Map.of())).isEmpty();
  }
}
