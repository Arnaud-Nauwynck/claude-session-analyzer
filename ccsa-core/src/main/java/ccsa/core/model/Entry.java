package ccsa.core.model;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;

/**
 * One line of a session JSONL file, typed by its {@code type} field.
 *
 * <p>Switch over the permitted types without a default branch; a new variant then fails to compile
 * where it is not handled.
 */
public sealed interface Entry
    permits UserEntry, AssistantEntry, SystemEntry, SummaryEntry, UnknownEntry {

  /** The fields common to all entries. */
  EntryHeader header();

  default String uuid() {
    return header().uuid();
  }

  default String parentUuid() {
    return header().parentUuid();
  }

  default String sessionId() {
    return header().sessionId();
  }

  default Instant timestamp() {
    return header().timestamp();
  }

  default SourcePos pos() {
    return header().pos();
  }

  /** The complete source object, including fields this model does not map. */
  default ObjectNode raw() {
    return header().raw();
  }

  /**
   * This entry as JSON, rebuilt from the typed model: the source object with every mapped field
   * written from the model, and unmapped fields kept. Comparing it with the source line checks the
   * typed mapping for loss or alteration.
   */
  default ObjectNode toJson() {
    return EntryJson.toJson(this);
  }
}
