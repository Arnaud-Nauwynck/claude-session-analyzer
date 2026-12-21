package ccsa.core.model;

/**
 * {@code type: "summary"}.
 *
 * @param summary the summary text, or null when absent
 * @param leafUuid the {@code leafUuid} the summary refers to, or null
 */
public record SummaryEntry(EntryHeader header, String summary, String leafUuid) implements Entry {}
