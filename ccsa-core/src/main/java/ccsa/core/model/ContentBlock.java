package ccsa.core.model;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** One element of a message's {@code content} array. Every block keeps its raw JSON. */
public sealed interface ContentBlock
    permits TextBlock, ThinkingBlock, ToolUseBlock, ToolResultBlock, ImageBlock, UnknownBlock {

  /** The block as it appears in the source file. */
  ObjectNode raw();
}
