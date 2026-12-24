package ccsa.core.session;

import ccsa.core.model.ContentBlock;
import ccsa.core.model.Entry;
import ccsa.core.model.TextBlock;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.model.UserEntry;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds a {@link Session} from the parsed files that belong to it. A pure function: the same
 * inputs always give an equal result, and the order of the input files does not matter.
 *
 * <ul>
 *   <li><b>Dedup by uuid.</b> A resumed session's file starts with copies of earlier entries. When
 *       a uuid occurs more than once, the occurrence in the file named after the entry's own {@code
 *       sessionId} wins (the original owner); otherwise the earliest in (file path, line).
 *   <li><b>Resume or fork.</b> If the main file starts with entries whose {@code sessionId} is
 *       another session, the session is resumed and that session is its parent. A fork that copies
 *       its parent's prefix looks the same in the file (the copied entries keep the parent's {@code
 *       sessionId}), so the decision is: a copied prefix is reported as {@code resumed} with the
 *       copied-from session as parent. The fork itself is visible in the tree, as a fork point in
 *       the parent's file, not in this one. Without a copied prefix, a {@code derived-from} entry
 *       ending in {@code via: "fork"} also names the parent, and a {@code SessionStart:resume} hook
 *       entry marks a session resumed in its own file (no parent). A {@code continued-in} entry
 *       names the successor.
 *   <li><b>Tree.</b> Entries are linked by {@code parentUuid}. The main chain runs from the root to
 *       the latest non-sidechain leaf of the main agent (max timestamp, then earliest position). A
 *       fork point has more than one non-sidechain child.
 *   <li><b>Subagents.</b> Files under {@code <session>/subagents/} belong to agents. An agent is
 *       linked to the {@code tool_use} whose {@code tool_result} carries its {@code agentId} in the
 *       main agent's {@code toolUseResult}.
 *   <li><b>Prompts.</b> Each entry gets the uuid of the nearest user prompt on its parent chain. A
 *       prompt is a user entry that is neither a tool result nor meta.
 * </ul>
 */
public final class SessionAssembler {

  private static final String SUBAGENTS_DIR = "subagents";
  private static final String AGENT_PREFIX = "agent-";

  private SessionAssembler() {}

  /**
   * Assembles the session {@code sessionId} from {@code files}, which should contain its main file,
   * its subagent files and any resumed predecessor files.
   *
   * @throws IllegalArgumentException if there is no main file for {@code sessionId}
   */
  public static Session assemble(String sessionId, List<SourceFile> files) {
    return assemble(sessionId, files, null);
  }

  /**
   * As {@link #assemble(String, List)}, with a {@link PredecessorResolver} for resumed predecessors
   * whose files are not given. When the main file names no foreign session, but an entry's {@code
   * parentUuid} points to an entry that is not in the files, the resolver names the session that
   * owns it; that session becomes the parent. A null resolver gives the two-argument behaviour.
   */
  public static Session assemble(
      String sessionId, List<SourceFile> files, PredecessorResolver resolver) {
    List<SourceFile> sorted = new ArrayList<>(files);
    sorted.sort(Comparator.comparing(f -> f.path().toString()));
    SourceFile main = null;
    for (SourceFile f : sorted) {
      if (isMainFile(f.path(), sessionId)) {
        main = f;
        break;
      }
    }
    if (main == null) {
      throw new IllegalArgumentException("no main file for session " + sessionId);
    }

    List<Node> nodes = dedupAndBuildNodes(sorted);
    linkParents(nodes);
    Node leaf = markMainChain(nodes);
    Map<Node, String> prompts = promptsOf(nodes);
    List<Node> order = treeOrder(nodes);

    List<SessionEntry> entries = new ArrayList<>();
    for (Node n : order) {
      entries.add(new SessionEntry(n.entry, n.agentId, n.onMainChain, n.forkPoint, prompts.get(n)));
    }
    List<String> mainChain = new ArrayList<>();
    for (Node n = leaf; n != null; n = n.parent) {
      mainChain.add(0, n.uuid);
    }

    Map<String, Agent> agents = agentsOf(sessionId, entries, sorted);
    boolean resumed = false;
    String parentSessionId = null;
    for (SourceFile f : sorted) {
      if (!isMainFile(f.path(), sessionId)) {
        continue;
      }
      for (Entry e : f.entries()) {
        String sid = e.sessionId();
        if (sid == null) {
          continue;
        }
        if (sid.equals(sessionId)) {
          break;
        }
        resumed = true;
        parentSessionId = sid;
        break;
      }
      break;
    }
    if (!resumed) {
      String forkedFrom = forkParentOf(sessionId, entries);
      if (forkedFrom != null) {
        resumed = true;
        parentSessionId = forkedFrom;
      }
    }
    if (!resumed && resolver != null) {
      String owner = predecessorOf(nodes, resolver);
      if (owner != null && !owner.equals(sessionId)) {
        resumed = true;
        parentSessionId = owner;
      }
    }
    // Resuming in place appends to the same file: there is no parent, only the hook's trace.
    if (!resumed) {
      resumed = hasResumeHook(sessionId, entries);
    }

    Set<String> branches = new TreeSet<>();
    Set<String> versions = new TreeSet<>();
    String cwd = null;
    Instant first = null;
    Instant last = null;
    for (SessionEntry se : entries) {
      Entry e = se.entry();
      if (e.header().gitBranch() != null) {
        branches.add(e.header().gitBranch());
      }
      if (e.header().version() != null) {
        versions.add(e.header().version());
      }
      if (cwd == null) {
        cwd = e.header().cwd();
      }
      Instant t = e.timestamp();
      if (t != null) {
        first = first == null || t.isBefore(first) ? t : first;
        last = last == null || t.isAfter(last) ? t : last;
      }
    }

    return new Session(
        sessionId,
        main.path().getParent() == null
            ? ""
            : String.valueOf(main.path().getParent().getFileName()),
        cwd,
        List.copyOf(branches),
        List.copyOf(versions),
        resumed,
        parentSessionId,
        continuedInOf(sessionId, entries),
        first,
        last,
        entries,
        mainChain,
        agents);
  }

  /**
   * The session this one was forked from: the last item of the latest {@code derived-from} entry of
   * this session, when it is {@code via: "fork"}. A later item such as {@code via: "clear"} means a
   * new conversation was started after the fork, so it is not one any more.
   */
  private static String forkParentOf(String sessionId, List<SessionEntry> entries) {
    String parent = null;
    for (SessionEntry se : entries) {
      if (!isOwnMainEntry(sessionId, se, "derived-from")) {
        continue;
      }
      JsonNode sessions = se.entry().raw().path("sessions");
      JsonNode latest = sessions.path(sessions.size() - 1);
      String id = latest.path("id").asText(null);
      parent = "fork".equals(latest.path("via").asText()) && !sessionId.equals(id) ? id : null;
    }
    return parent;
  }

  /** The {@code continuedInSessionId} of the latest {@code continued-in} entry, or null. */
  private static String continuedInOf(String sessionId, List<SessionEntry> entries) {
    String next = null;
    for (SessionEntry se : entries) {
      if (isOwnMainEntry(sessionId, se, "continued-in")) {
        next = se.entry().raw().path("continuedInSessionId").asText(null);
      }
    }
    return next;
  }

  /** Whether a {@code SessionStart:resume} hook ran for this session. */
  private static boolean hasResumeHook(String sessionId, List<SessionEntry> entries) {
    return entries.stream()
        .anyMatch(
            se ->
                isOwnMainEntry(sessionId, se, "attachment")
                    && "SessionStart:resume"
                        .equals(se.entry().raw().path("attachment").path("hookName").asText()));
  }

  private static boolean isOwnMainEntry(String sessionId, SessionEntry se, String type) {
    return se.agentId() == null
        && type.equals(se.entry().header().type())
        && sessionId.equals(se.entry().sessionId());
  }

  /** A candidate entry: one occurrence in one file, before dedup. */
  private record Candidate(Entry entry, Path file, int fileIndex, int lineNo, String agentId) {}

  /** One kept entry in the tree. */
  private static final class Node {
    final Entry entry;
    final String uuid;
    final String agentId;
    final String fileName;
    final long order;
    Node parent;
    final List<Node> children = new ArrayList<>();
    boolean onMainChain;
    boolean forkPoint;

    Node(Entry entry, String uuid, String agentId, String fileName, long order) {
      this.entry = entry;
      this.uuid = uuid;
      this.agentId = agentId;
      this.fileName = fileName;
      this.order = order;
    }

    boolean isMainAgent() {
      return agentId == null;
    }
  }

  private static boolean isMainFile(Path file, String sessionId) {
    return String.valueOf(file.getFileName()).equals(sessionId + ".jsonl") && !isSubagentFile(file);
  }

  private static boolean isSubagentFile(Path file) {
    Path dir = file.getParent();
    return dir != null
        && dir.getFileName() != null
        && dir.getFileName().toString().equals(SUBAGENTS_DIR);
  }

  private static String agentIdOf(Path file) {
    String name = String.valueOf(file.getFileName());
    if (!name.endsWith(".jsonl")) {
      return null;
    }
    String stem = name.substring(0, name.length() - ".jsonl".length());
    return stem.startsWith(AGENT_PREFIX) ? stem.substring(AGENT_PREFIX.length()) : stem;
  }

  private static String stemOf(Path file) {
    String name = String.valueOf(file.getFileName());
    return name.endsWith(".jsonl") ? name.substring(0, name.length() - ".jsonl".length()) : name;
  }

  /** Keeps one occurrence per uuid; entries without a uuid are all kept. */
  private static List<Node> dedupAndBuildNodes(List<SourceFile> sorted) {
    List<Candidate> all = new ArrayList<>();
    for (int i = 0; i < sorted.size(); i++) {
      SourceFile f = sorted.get(i);
      String agent = isSubagentFile(f.path()) ? agentIdOf(f.path()) : null;
      for (Entry e : f.entries()) {
        all.add(new Candidate(e, f.path(), i, (int) e.pos().lineNo(), agent));
      }
    }
    all.sort(
        Comparator.<Candidate>comparingInt(Candidate::fileIndex)
            .thenComparingInt(Candidate::lineNo));

    Map<String, Candidate> winner = new HashMap<>();
    List<Candidate> noUuid = new ArrayList<>();
    for (Candidate c : all) {
      String uuid = c.entry().uuid();
      if (uuid == null) {
        noUuid.add(c);
        continue;
      }
      Candidate current = winner.get(uuid);
      if (current == null || (!isOwner(current) && isOwner(c))) {
        winner.put(uuid, c);
      }
    }

    List<Node> nodes = new ArrayList<>();
    long order = 0;
    for (Candidate c : all) {
      String uuid = c.entry().uuid();
      if (uuid == null) {
        nodes.add(nodeOf(c, order++));
      } else if (winner.get(uuid) == c) {
        nodes.add(nodeOf(c, order++));
      }
    }
    return nodes;
  }

  private static boolean isOwner(Candidate c) {
    return c.entry().sessionId() != null && stemOf(c.file()).equals(c.entry().sessionId());
  }

  private static Node nodeOf(Candidate c, long order) {
    return new Node(
        c.entry(), c.entry().uuid(), c.agentId(), String.valueOf(c.file().getFileName()), order);
  }

  private static void linkParents(List<Node> nodes) {
    Map<String, Node> byUuid = new HashMap<>();
    for (Node n : nodes) {
      if (n.uuid != null) {
        byUuid.put(n.uuid, n);
      }
    }
    for (Node n : nodes) {
      String p = n.entry.parentUuid();
      if (p == null || p.equals(n.uuid)) {
        continue;
      }
      Node parent = byUuid.get(p);
      if (parent != null) {
        n.parent = parent;
        parent.children.add(n);
      }
    }
    for (Node n : nodes) {
      n.children.sort(byOrder());
    }
  }

  private static Comparator<Node> byOrder() {
    return Comparator.comparing(
            (Node n) -> n.entry.timestamp(), Comparator.nullsLast(Comparator.naturalOrder()))
        .thenComparingLong(n -> n.order);
  }

  /** Marks the main chain and the fork points; the chain is found from the latest main leaf. */
  private static Node markMainChain(List<Node> nodes) {
    for (Node n : nodes) {
      if (n.isMainAgent() && !n.entry.header().isSidechain()) {
        long mainChildren = 0;
        for (Node c : n.children) {
          if (c.isMainAgent() && !c.entry.header().isSidechain()) {
            mainChildren++;
          }
        }
        n.forkPoint = mainChildren > 1;
      }
    }
    Node best = null;
    for (Node n : nodes) {
      if (n.uuid == null || !n.isMainAgent() || n.entry.header().isSidechain() || !isMainLeaf(n)) {
        continue;
      }
      if (best == null || isLaterLeaf(n, best)) {
        best = n;
      }
    }
    Set<Node> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    for (Node n = best; n != null && seen.add(n); n = n.parent) {
      n.onMainChain = true;
    }
    return best;
  }

  private static boolean isMainLeaf(Node n) {
    for (Node c : n.children) {
      if (c.isMainAgent() && !c.entry.header().isSidechain()) {
        return false;
      }
    }
    return true;
  }

  /** Later timestamp wins; on a tie the earlier position wins. */
  private static boolean isLaterLeaf(Node candidate, Node best) {
    Instant a = candidate.entry.timestamp();
    Instant b = best.entry.timestamp();
    if (a != null && b != null && !a.equals(b)) {
      return a.isAfter(b);
    }
    if (a != null && b == null) {
      return true;
    }
    if (a == null && b != null) {
      return false;
    }
    return candidate.order < best.order;
  }

  /** The nearest user prompt on the parent chain of each node, the node itself included. */
  private static Map<Node, String> promptsOf(List<Node> nodes) {
    Map<Node, String> memo = new IdentityHashMap<>();
    for (Node n : nodes) {
      Deque<Node> path = new ArrayDeque<>();
      Set<Node> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
      String found = null;
      for (Node cur = n; cur != null && seen.add(cur); cur = cur.parent) {
        if (memo.containsKey(cur)) {
          found = memo.get(cur);
          break;
        }
        path.push(cur);
        if (isPrompt(cur.entry)) {
          found = cur.uuid;
          break;
        }
      }
      for (Node p : path) {
        memo.put(p, found);
      }
    }
    return memo;
  }

  /** Slash commands that Claude Code runs itself: they ask nothing of the model. */
  private static final Set<String> LOCAL_COMMANDS =
      Set.of(
          "add-dir",
          "agents",
          "bashes",
          "clear",
          "color",
          "compact",
          "config",
          "context",
          "copy",
          "cost",
          "doctor",
          "effort",
          "exit",
          "export",
          "fast",
          "help",
          "hooks",
          "ide",
          "login",
          "logout",
          "mcp",
          "memory",
          "model",
          "permissions",
          "plugin",
          "release-notes",
          "reload-plugins",
          "rename",
          "resume",
          "rewind",
          "stats",
          "status",
          "statusline",
          "tasks",
          "terminal-setup",
          "theme",
          "upgrade",
          "usage",
          "vim");

  private static final Pattern COMMAND_NAME =
      Pattern.compile("<command-name>\\s*/?([^<]*?)\\s*</command-name>");

  private static final Pattern COMMAND_ARGS =
      Pattern.compile("<command-args>(.*?)</command-args>", Pattern.DOTALL);

  /**
   * Whether an entry is a user prompt: a non-meta user entry that is not only tool results, and not
   * written by Claude Code itself (compaction summary, task notification, output or run of a local
   * slash command). A custom slash command or skill is a prompt.
   */
  public static boolean isPrompt(Entry e) {
    if (!(e instanceof UserEntry u)
        || e.raw().path("isMeta").asBoolean(false)
        || e.raw().path("isCompactSummary").asBoolean(false)) {
      return false;
    }
    List<ContentBlock> content = u.message().content();
    if (content.isEmpty()) {
      return true;
    }
    if (content.stream().allMatch(ToolResultBlock.class::isInstance)) {
      return false;
    }
    String text = textOf(u).strip();
    if (text.startsWith("<task-notification>") || text.startsWith("<local-command-")) {
      return false;
    }
    String command = commandName(text);
    return command == null || !LOCAL_COMMANDS.contains(command);
  }

  /** The text of a prompt as the user typed it: {@code /name args} for a slash command. */
  public static String promptText(UserEntry u) {
    String text = textOf(u);
    String command = commandName(text.strip());
    if (command == null) {
      return text;
    }
    Matcher args = COMMAND_ARGS.matcher(text);
    String tail = args.find() ? args.group(1).strip() : "";
    return tail.isEmpty() ? "/" + command : "/" + command + " " + tail;
  }

  private static String textOf(UserEntry u) {
    StringBuilder sb = new StringBuilder();
    for (ContentBlock b : u.message().content()) {
      if (b instanceof TextBlock t && t.text() != null) {
        sb.append(t.text());
      }
    }
    return sb.toString();
  }

  /** The command of a slash command entry, without the slash, or null for other texts. */
  private static String commandName(String text) {
    if (!text.startsWith("<command-name>") && !text.startsWith("<command-message>")) {
      return null;
    }
    Matcher m = COMMAND_NAME.matcher(text);
    return m.find() ? m.group(1) : null;
  }

  /**
   * The session owning the first dangling parent reference: an entry whose {@code parentUuid} is
   * not among the kept nodes, and that the resolver knows. Null when there is none.
   */
  private static String predecessorOf(List<Node> nodes, PredecessorResolver resolver) {
    Set<String> present = new java.util.HashSet<>();
    for (Node n : nodes) {
      if (n.uuid != null) {
        present.add(n.uuid);
      }
    }
    for (Node n : nodes) {
      String p = n.entry.parentUuid();
      if (p != null && !present.contains(p)) {
        String owner = resolver.sessionIdOf(p);
        if (owner != null) {
          return owner;
        }
      }
    }
    return null;
  }

  /** Depth-first tree order: roots and children by (timestamp, position); cycles last. */
  private static List<Node> treeOrder(List<Node> nodes) {
    List<Node> roots = new ArrayList<>();
    List<Node> noUuid = new ArrayList<>();
    for (Node n : nodes) {
      if (n.uuid == null) {
        noUuid.add(n);
      } else if (n.parent == null) {
        roots.add(n);
      }
    }
    roots.sort(byOrder());
    List<Node> out = new ArrayList<>();
    Set<Node> visited = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    Deque<Node> stack = new ArrayDeque<>();
    for (int i = roots.size() - 1; i >= 0; i--) {
      stack.push(roots.get(i));
    }
    while (!stack.isEmpty()) {
      Node n = stack.pop();
      if (!visited.add(n)) {
        continue;
      }
      out.add(n);
      for (int i = n.children.size() - 1; i >= 0; i--) {
        stack.push(n.children.get(i));
      }
    }
    // Nodes never reached from a root sit on a parentUuid cycle. Keep them, in position order.
    List<Node> rest = new ArrayList<>();
    for (Node n : nodes) {
      if (n.uuid != null && !visited.contains(n)) {
        rest.add(n);
      }
    }
    rest.sort(byOrder());
    out.addAll(rest);
    out.addAll(noUuid);
    return out;
  }

  /** Subagents: one entry per agent id, linked to the tool_use that produced it. */
  private static Map<String, Agent> agentsOf(
      String sessionId, List<SessionEntry> entries, List<SourceFile> files) {
    Map<String, Integer> counts = new TreeMap<>();
    for (SessionEntry se : entries) {
      if (se.agentId() != null) {
        counts.merge(se.agentId(), 1, Integer::sum);
      }
    }
    Set<String> agentIds = new TreeSet<>(counts.keySet());
    for (SourceFile f : files) {
      if (isSubagentFile(f.path())) {
        String id = agentIdOf(f.path());
        if (id != null) {
          agentIds.add(id);
        }
      }
    }
    Map<String, String> toolUseByAgent = new HashMap<>();
    for (SessionEntry se : entries) {
      JsonNode tur = se.entry().raw().get("toolUseResult");
      if (tur == null || !tur.isObject() || !tur.has("agentId")) {
        continue;
      }
      String agentId = tur.get("agentId").asText();
      // A subagent may start subagents, so its own entries count too, except about itself.
      if (agentId.equals(se.agentId()) || !(se.entry() instanceof UserEntry u)) {
        continue;
      }
      for (ContentBlock b : u.message().content()) {
        if (b instanceof ToolResultBlock tr && tr.toolUseId() != null) {
          toolUseByAgent.putIfAbsent(agentId, tr.toolUseId());
          break;
        }
      }
    }
    Map<String, Agent> agents = new LinkedHashMap<>();
    for (String id : agentIds) {
      agents.put(id, new Agent(id, toolUseByAgent.get(id), counts.getOrDefault(id, 0)));
    }
    return agents;
  }
}
