package ccsa.core.model;

/**
 * An entry type this model does not map yet (for example {@code file-history-snapshot} or {@code
 * queue-operation}), or an entry without a {@code type}. The type string is in {@code
 * header().type()} and the full object in {@code raw()}.
 */
public record UnknownEntry(EntryHeader header) implements Entry {}
