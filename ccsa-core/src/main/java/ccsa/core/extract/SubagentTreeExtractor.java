package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.model.TokenUsage;
import ccsa.core.session.Agent;
import ccsa.core.session.AssistantTurn;
import ccsa.core.session.AssistantTurns;
import ccsa.core.session.Session;
import ccsa.core.session.SessionEntry;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * E10: one {@link SubagentRow} per subagent, in tree order. A subagent is linked to the Agent or
 * Task call that started it ({@link Agent#parentToolUseId()}); the agent that made that call is its
 * parent, so nested subagents get {@code depth} above 1.
 *
 * <p>An agent whose parent chain loops is treated as a top-level subagent, so every subagent of the
 * session gets a row. Subagents without any kept entry have no entry uuid and produce no row.
 */
public final class SubagentTreeExtractor implements Extractor<SubagentRow> {

  public static final String ID = "E10";

  /** Tool names that start a subagent. */
  private static final Set<String> SPAWN_TOOLS = Set.of("Agent", "Task");

  /** Maximum length of the prompt head. */
  static final int PROMPT_HEAD_MAX = 300;

  /** Key of the main agent in the maps below. */
  private static final String MAIN = "";

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<SubagentRow> rowType() {
    return SubagentRow.class;
  }

  /** What is known about one subagent before the tree is laid out. */
  private static final class Node {
    final String agentId;
    final Agent agent;

    /** The Agent/Task call that started it, or null. */
    final ToolCall spawn;

    String parentKey;
    Instant start;
    Instant end;
    String firstUuid;

    Node(String agentId, Agent agent, ToolCall spawn) {
      this.agentId = agentId;
      this.agent = agent;
      this.spawn = spawn;
    }
  }

  @Override
  public Stream<SubagentRow> extract(Session s, ExtractContext ctx) {
    if (s.agents().isEmpty()) {
      return Stream.empty();
    }
    List<ToolCall> calls = ToolCalls.pair(s);

    Map<String, ToolCall> spawnByToolUse = new HashMap<>();
    Map<String, List<ToolCall>> callsByAgent = new HashMap<>();
    for (ToolCall c : calls) {
      if (c.name() == null) {
        continue;
      }
      callsByAgent.computeIfAbsent(keyOf(c.agentId()), k -> new ArrayList<>()).add(c);
      if (SPAWN_TOOLS.contains(c.name())) {
        spawnByToolUse.putIfAbsent(c.toolUseId(), c);
      }
    }

    Map<String, TokenUsage> tokensByAgent = new HashMap<>();
    for (AssistantTurn t : AssistantTurns.group(s, calls)) {
      if (t.agentId() != null) {
        tokensByAgent.merge(t.agentId(), t.usage(), SubagentTreeExtractor::add);
      }
    }

    Map<String, Node> nodes = new LinkedHashMap<>();
    for (Map.Entry<String, Agent> e : s.agents().entrySet()) {
      Agent a = e.getValue();
      ToolCall spawn = a.parentToolUseId() == null ? null : spawnByToolUse.get(a.parentToolUseId());
      nodes.put(e.getKey(), new Node(e.getKey(), a, spawn));
    }
    for (SessionEntry se : s.entries()) {
      if (se.agentId() == null) {
        continue;
      }
      Node n = nodes.get(se.agentId());
      if (n == null) {
        continue;
      }
      Instant ts = se.entry().timestamp();
      if (n.firstUuid == null) {
        n.firstUuid = se.entry().uuid();
      }
      if (ts != null) {
        n.start = n.start == null || ts.isBefore(n.start) ? ts : n.start;
        n.end = n.end == null || ts.isAfter(n.end) ? ts : n.end;
      }
    }
    for (Node n : nodes.values()) {
      n.parentKey = n.spawn == null ? MAIN : keyOf(n.spawn.agentId());
    }
    breakParentLoops(nodes);

    Map<String, List<Node>> children = new HashMap<>();
    for (Node n : nodes.values()) {
      children.computeIfAbsent(n.parentKey, k -> new ArrayList<>()).add(n);
    }
    Comparator<Node> order =
        Comparator.comparing((Node n) -> n.start, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(n -> n.agentId);
    for (List<Node> siblings : children.values()) {
      siblings.sort(order);
    }

    List<SubagentRow> out = new ArrayList<>();
    emitChildren(s, MAIN, "", 1, children, tokensByAgent, callsByAgent, out);
    return out.stream();
  }

  /** Depth-first emission of the subagents below {@code parentKey}. */
  private static void emitChildren(
      Session s,
      String parentKey,
      String parentPath,
      int depth,
      Map<String, List<Node>> children,
      Map<String, TokenUsage> tokensByAgent,
      Map<String, List<ToolCall>> callsByAgent,
      List<SubagentRow> out) {
    for (Node n : children.getOrDefault(parentKey, List.of())) {
      String path = parentPath.isEmpty() ? n.agentId : parentPath + "/" + n.agentId;
      if (n.firstUuid != null) {
        out.add(row(s, n, depth, path, tokensByAgent, callsByAgent));
      }
      emitChildren(s, n.agentId, path, depth + 1, children, tokensByAgent, callsByAgent, out);
    }
  }

  private static SubagentRow row(
      Session s,
      Node n,
      int depth,
      String path,
      Map<String, TokenUsage> tokensByAgent,
      Map<String, List<ToolCall>> callsByAgent) {
    TokenUsage tokens = tokensByAgent.getOrDefault(n.agentId, TokenUsage.ZERO);
    int toolCount = 0;
    int errorCount = 0;
    for (ToolCall c : callsByAgent.getOrDefault(n.agentId, List.of())) {
      toolCount++;
      if (c.status() == ToolCall.Status.ERROR) {
        errorCount++;
      }
    }
    JsonNode input = n.spawn == null ? null : n.spawn.input();
    String entryUuid =
        n.spawn != null && n.spawn.entryUuid() != null ? n.spawn.entryUuid() : n.firstUuid;
    return new SubagentRow(
        s.id(),
        n.agentId,
        entryUuid,
        n.agent.parentToolUseId(),
        n.parentKey.equals(MAIN) ? null : n.parentKey,
        text(input, "subagent_type"),
        text(input, "description"),
        head(text(input, "prompt")),
        depth,
        path,
        n.start,
        n.end,
        toolCount,
        errorCount,
        tokens.input(),
        tokens.output(),
        tokens.cacheRead(),
        tokens.cacheCreation());
  }

  /**
   * Makes every agent reach the main agent through its parents: an agent whose parent chain loops
   * is re-parented to the main agent.
   */
  private static void breakParentLoops(Map<String, Node> nodes) {
    for (Node n : nodes.values()) {
      Set<String> seen = new HashSet<>();
      String key = n.agentId;
      while (true) {
        Node cur = nodes.get(key);
        if (cur == null) {
          n.parentKey = MAIN;
          break;
        }
        if (!seen.add(key)) {
          n.parentKey = MAIN;
          break;
        }
        if (cur.parentKey.equals(MAIN)) {
          break;
        }
        key = cur.parentKey;
      }
    }
  }

  private static String keyOf(String agentId) {
    return agentId == null ? MAIN : agentId;
  }

  private static String text(JsonNode input, String field) {
    return input == null ? null : input.path(field).asText(null);
  }

  /** The first {@value #PROMPT_HEAD_MAX} characters of a prompt, or null. */
  static String head(String prompt) {
    if (prompt == null) {
      return null;
    }
    if (prompt.length() <= PROMPT_HEAD_MAX) {
      return prompt;
    }
    return prompt.substring(0, prompt.offsetByCodePoints(0, PROMPT_HEAD_MAX));
  }

  private static TokenUsage add(TokenUsage a, TokenUsage b) {
    return new TokenUsage(
        a.input() + b.input(),
        a.output() + b.output(),
        a.cacheRead() + b.cacheRead(),
        a.cacheCreation() + b.cacheCreation());
  }
}
