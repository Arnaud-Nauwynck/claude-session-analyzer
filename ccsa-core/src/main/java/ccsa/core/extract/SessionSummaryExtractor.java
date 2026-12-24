package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.model.AssistantEntry;
import ccsa.core.model.Entry;
import ccsa.core.model.SummaryEntry;
import ccsa.core.model.TokenUsage;
import ccsa.core.model.UserEntry;
import ccsa.core.session.AssistantTurn;
import ccsa.core.session.AssistantTurns;
import ccsa.core.session.Session;
import ccsa.core.session.SessionAssembler;
import ccsa.core.session.SessionEntry;
import ccsa.core.session.ToolCall;
import ccsa.core.session.ToolCalls;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * E01: one {@link SessionSummaryRow} per session. Deterministic: values come from the assembled
 * session only, never from the wall clock.
 *
 * <p>Title rule: the text of the latest {@code summary} entry; otherwise the latest {@code
 * ai-title} entry; otherwise the first line of the first prompt of the main agent (see {@link
 * SessionAssembler#isPrompt}), truncated to {@value #TITLE_MAX} characters. Sessions without any
 * entry produce no row, since the row needs an entry uuid.
 */
public final class SessionSummaryExtractor implements Extractor<SessionSummaryRow> {

  public static final String ID = "E01";

  /** Maximum length of a title taken from a prompt. */
  static final int TITLE_MAX = 120;

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<SessionSummaryRow> rowType() {
    return SessionSummaryRow.class;
  }

  @Override
  public Stream<SessionSummaryRow> extract(Session s, ExtractContext ctx) {
    if (s.entries().isEmpty()) {
      return Stream.empty();
    }
    return Stream.of(row(s, ctx));
  }

  private static SessionSummaryRow row(Session s, ExtractContext ctx) {
    List<ToolCall> calls = ToolCalls.pair(s);
    List<AssistantTurn> turns = AssistantTurns.group(s, calls);

    Map<String, Entry> byUuid = new HashMap<>();
    for (SessionEntry se : s.entries()) {
      if (se.entry().uuid() != null) {
        byUuid.putIfAbsent(se.entry().uuid(), se.entry());
      }
    }
    Optional<String> branch = lastOnMainChain(s, byUuid, e -> e.header().gitBranch());
    Optional<String> version = lastOnMainChain(s, byUuid, e -> e.header().version());

    Optional<String> kind =
        lastOnMainChain(s, byUuid, e -> e.raw().path("sessionKind").asText(null));

    Set<String> models = new TreeSet<>();
    Map<String, TokenUsage> perMessage = new HashMap<>();
    int userPrompts = 0;
    String latestSummary = null;
    String aiTitle = null;
    for (SessionEntry se : s.entries()) {
      Entry e = se.entry();
      if (e instanceof AssistantEntry a) {
        if (a.message().model() != null) {
          models.add(a.message().model());
        }
        if (a.message().id() != null) {
          perMessage.putIfAbsent(se.agentId() + "|" + a.message().id(), a.message().usage());
        }
      }
      if (se.agentId() == null && SessionAssembler.isPrompt(e)) {
        userPrompts++;
      }
      if (e instanceof SummaryEntry sum && sum.summary() != null) {
        latestSummary = sum.summary();
      }
      if (se.agentId() == null && "ai-title".equals(e.header().type())) {
        aiTitle = e.raw().path("aiTitle").asText(aiTitle);
      }
    }
    TokenUsage tokens = sum(perMessage.values());

    int mainTurns = 0;
    for (AssistantTurn t : turns) {
      if (t.agentId() == null) {
        mainTurns++;
      }
    }
    int toolCallCount = 0;
    for (ToolCall c : calls) {
      if (c.name() != null) {
        toolCallCount++;
      }
    }

    String cwd = s.cwd();
    String repoRoot = cwd == null ? null : ctx.repoRoots().repoRoot(cwd);
    Duration span =
        s.firstTimestamp() != null && s.lastTimestamp() != null
            ? Duration.between(s.firstTimestamp(), s.lastTimestamp())
            : null;

    return new SessionSummaryRow(
        s.id(),
        s.project(),
        cwd,
        repoRoot,
        branch.orElse(null),
        s.gitBranches(),
        s.firstTimestamp(),
        s.lastTimestamp(),
        span == null ? null : span.toMillis(),
        List.copyOf(models),
        mainTurns,
        userPrompts,
        toolCallCount,
        title(s, latestSummary, aiTitle),
        version.orElse(null),
        s.versions(),
        s.resumed(),
        s.parentSessionId(),
        s.agents().size(),
        s.entries().get(0).entry().uuid(),
        tokens.input(),
        tokens.output(),
        tokens.cacheRead(),
        tokens.cacheCreation(),
        s.continuedInSessionId(),
        kind.orElse(null));
  }

  /** The header value of the last main-chain entry that has one. */
  private static Optional<String> lastOnMainChain(
      Session s, Map<String, Entry> byUuid, Function<Entry, String> field) {
    String found = null;
    for (String uuid : s.mainChain()) {
      Entry e = byUuid.get(uuid);
      if (e != null && field.apply(e) != null) {
        found = field.apply(e);
      }
    }
    return Optional.ofNullable(found);
  }

  private static String title(Session s, String summary, String aiTitle) {
    if (summary != null) {
      return summary;
    }
    return aiTitle != null ? truncate(aiTitle) : firstPromptTitle(s).orElse(null);
  }

  private static Optional<String> firstPromptTitle(Session s) {
    for (SessionEntry se : s.entries()) {
      if (se.agentId() != null || !SessionAssembler.isPrompt(se.entry())) {
        continue;
      }
      String line = firstLine(SessionAssembler.promptText((UserEntry) se.entry()));
      if (!line.isEmpty()) {
        return Optional.of(truncate(line));
      }
    }
    return Optional.empty();
  }

  /** The first line of a text, trimmed. */
  static String firstLine(String text) {
    String line = text.strip();
    int nl = line.indexOf('\n');
    return (nl < 0 ? line : line.substring(0, nl)).strip();
  }

  /** At most {@value #TITLE_MAX} code points of {@code text}. */
  static String truncate(String text) {
    return ccsa.core.text.Texts.head(text, TITLE_MAX);
  }

  private static TokenUsage sum(Iterable<TokenUsage> usages) {
    long in = 0, out = 0, read = 0, create = 0;
    for (TokenUsage u : usages) {
      in += u.input();
      out += u.output();
      read += u.cacheRead();
      create += u.cacheCreation();
    }
    return new TokenUsage(in, out, read, create);
  }
}
