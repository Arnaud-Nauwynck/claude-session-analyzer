package ccsa.core.model;

/** {@code type: "assistant"}: a model response. */
public record AssistantEntry(EntryHeader header, Message message) implements Entry {}
