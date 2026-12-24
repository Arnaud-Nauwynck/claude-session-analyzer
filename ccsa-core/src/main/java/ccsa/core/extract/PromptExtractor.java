package ccsa.core.extract;

import ccsa.core.context.ExtractContext;
import ccsa.core.model.ContentBlock;
import ccsa.core.model.ImageBlock;
import ccsa.core.model.TextBlock;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.model.UserEntry;
import ccsa.core.session.Session;
import ccsa.core.session.SessionEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * E08: one {@link PromptRow} per user entry that is not only tool results, in entry order, main
 * agent and subagents alike. Meta, command, reminder and compaction-summary entries are kept and
 * flagged, so the UI can filter them; tool-result-only entries never appear.
 */
public final class PromptExtractor implements Extractor<PromptRow> {

  public static final String ID = "E08";

  /** Texts Claude Code writes for slash commands and their output. */
  static final List<String> COMMAND_TAGS =
      List.of(
          "<command-name>",
          "<command-message>",
          "<command-args>",
          "<local-command-stdout>",
          "<local-command-caveat>",
          "<local-command-stderr>",
          "<task-notification>");

  static final String REMINDER_TAG = "<system-reminder>";

  @Override
  public String id() {
    return ID;
  }

  @Override
  public Class<PromptRow> rowType() {
    return PromptRow.class;
  }

  @Override
  public Stream<PromptRow> extract(Session s, ExtractContext ctx) {
    List<PromptRow> out = new ArrayList<>();
    for (SessionEntry se : s.entries()) {
      if (!(se.entry() instanceof UserEntry u) || u.uuid() == null) {
        continue;
      }
      if (isToolResultOnly(u)) {
        continue;
      }
      out.add(row(s, se, u));
    }
    return out.stream();
  }

  /** A user entry whose content has blocks, all of them tool results. */
  static boolean isToolResultOnly(UserEntry u) {
    List<ContentBlock> content = u.message().content();
    if (content.isEmpty()) {
      return false;
    }
    for (ContentBlock b : content) {
      if (!(b instanceof ToolResultBlock)) {
        return false;
      }
    }
    return true;
  }

  private static PromptRow row(Session s, SessionEntry se, UserEntry u) {
    StringBuilder text = new StringBuilder();
    boolean images = false;
    for (ContentBlock b : u.message().content()) {
      if (b instanceof TextBlock t) {
        text.append(t.text());
      } else if (b instanceof ImageBlock) {
        images = true;
      }
    }
    String body = text.toString();
    return new PromptRow(
        s.id(),
        se.agentId(),
        u.uuid(),
        u.timestamp(),
        body,
        body.codePointCount(0, body.length()),
        images,
        u.raw().path("isMeta").asBoolean(false),
        containsAny(body, COMMAND_TAGS),
        body.strip().startsWith(REMINDER_TAG),
        u.raw().path("isCompactSummary").asBoolean(false));
  }

  private static boolean containsAny(String text, List<String> needles) {
    for (String n : needles) {
      if (text.contains(n)) {
        return true;
      }
    }
    return false;
  }
}
