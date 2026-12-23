package ccsa.core.extract;

import static org.assertj.core.api.Assertions.assertThat;

import ccsa.core.model.TextBlock;
import ccsa.core.model.ToolResultBlock;
import ccsa.core.session.ToolCalls;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

class QuotedMarkersTest {

  private static ToolResultBlock result(String text, boolean error) {
    return new ToolResultBlock(
        "t1",
        JsonNodeFactory.instance.textNode(text),
        error,
        JsonNodeFactory.instance.objectNode());
  }

  @Test
  void quotedMarkersAreNotRejections() {
    String source = "String REJECTED = \"" + ToolCalls.REJECTED_TEXT + "\";";
    assertThat(ErrorEventExtractor.toolResultKind(result(source, false))).isNull();
    assertThat(ErrorEventExtractor.toolResultKind(result(ToolCalls.INTERRUPTED_TEXT, false)))
        .isNull();
    assertThat(ErrorEventExtractor.toolResultKind(result("failed: " + source, true)))
        .isEqualTo(ErrorEventRow.Kind.TOOL_ERROR);
  }

  @Test
  void realRejectionsAreStillFound() {
    assertThat(
            ErrorEventExtractor.toolResultKind(result(ToolCalls.REJECTED_TEXT + ". Stop.", true)))
        .isEqualTo(ErrorEventRow.Kind.TOOL_REJECTED);
    assertThat(
            ErrorEventExtractor.toolResultKind(
                result(ToolCalls.INTERRUPTED_TEXT + " for tool use]", true)))
        .isEqualTo(ErrorEventRow.Kind.USER_INTERRUPT);
  }

  @Test
  void nullTextIsEmpty() {
    assertThat(new TextBlock(null, JsonNodeFactory.instance.objectNode()).text()).isEmpty();
  }
}
