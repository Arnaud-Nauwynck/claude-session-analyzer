package ccsa.server.api;

import ccsa.store.Database;
import ccsa.store.SavedViewStore;
import ccsa.store.SavedViewStore.SavedView;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.UncheckedIOException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Named grid views: the column state, filters and grouping of one grid, saved under a name. */
@RestController
@RequestMapping("/api/v1/views")
@Tag(name = "views")
public class ViewController {

  private static final int MAX_LENGTH = 128;

  /**
   * What a view restores; the UI defines the entries.
   *
   * @param columnState AG Grid column state (order, width, visibility, pinning, sort)
   * @param filterModel AG Grid filter model
   * @param groupBy the grouped columns, outermost first
   */
  public record ViewState(
      List<Map<String, Object>> columnState,
      Map<String, Object> filterModel,
      List<String> groupBy) {

    public ViewState {
      columnState = columnState == null ? List.of() : columnState;
      filterModel = filterModel == null ? Map.of() : filterModel;
      groupBy = groupBy == null ? List.of() : groupBy;
    }
  }

  /** A view as a client writes it. An update keeps the grid and ignores {@code gridId}. */
  public record ViewInput(String gridId, String name, ViewState state, Boolean isDefault) {}

  /** A saved view. */
  public record View(
      long id,
      String gridId,
      String name,
      ViewState state,
      boolean isDefault,
      OffsetDateTime created,
      OffsetDateTime updated) {}

  private final Database db;
  private final ObjectMapper json;

  public ViewController(Database db, ObjectMapper json) {
    this.db = db;
    this.json = json;
  }

  @GetMapping
  @Operation(operationId = "listViews", summary = "The saved views of a grid, by name")
  public List<View> list(@RequestParam("gridId") String gridId) {
    return SavedViewStore.list(db, gridId).stream().map(this::view).toList();
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(operationId = "createView", summary = "Saves a new view")
  public View create(@RequestBody ViewInput input) {
    String gridId = required(input.gridId(), "gridId");
    String name = required(input.name(), "name");
    String state = stateJson(input);
    try {
      return view(SavedViewStore.insert(db, gridId, name, state, isDefault(input)));
    } catch (SavedViewStore.DuplicateNameException e) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
    }
  }

  @PutMapping("/{id}")
  @Operation(operationId = "updateView", summary = "Replaces the name, state and default flag")
  public View update(@PathVariable("id") long id, @RequestBody ViewInput input) {
    String name = required(input.name(), "name");
    String state = stateJson(input);
    try {
      return SavedViewStore.update(db, id, name, state, isDefault(input))
          .map(this::view)
          .orElseThrow(() -> unknown(id));
    } catch (SavedViewStore.DuplicateNameException e) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
    }
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(operationId = "deleteView", summary = "Deletes a view")
  public void delete(@PathVariable("id") long id) {
    if (!SavedViewStore.delete(db, id)) {
      throw unknown(id);
    }
  }

  private static ResponseStatusException unknown(long id) {
    return new ResponseStatusException(HttpStatus.NOT_FOUND, "unknown view: " + id);
  }

  private static boolean isDefault(ViewInput input) {
    return Boolean.TRUE.equals(input.isDefault());
  }

  private static String required(String value, String field) {
    String trimmed = value == null ? "" : value.strip();
    if (trimmed.isEmpty() || trimmed.length() > MAX_LENGTH) {
      throw new IllegalArgumentException(field + " must have 1 to " + MAX_LENGTH + " characters");
    }
    return trimmed;
  }

  private String stateJson(ViewInput input) {
    if (input.state() == null) {
      throw new IllegalArgumentException("state is required");
    }
    try {
      return json.writeValueAsString(input.state());
    } catch (JsonProcessingException e) {
      throw new UncheckedIOException(e);
    }
  }

  private View view(SavedView v) {
    try {
      return new View(
          v.id(),
          v.gridId(),
          v.name(),
          json.readValue(v.state(), ViewState.class),
          v.isDefault(),
          v.created(),
          v.updated());
    } catch (JsonProcessingException e) {
      throw new UncheckedIOException(e);
    }
  }
}
