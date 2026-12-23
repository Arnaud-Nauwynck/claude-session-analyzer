package ccsa.server.api;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Describes in OpenAPI the standard filters of {@link FileController}, which the endpoints read
 * from a catch-all parameter map that springdoc cannot describe. Keep in step with {@code
 * FileController.filter}.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Parameters({
  @Parameter(
      name = "from",
      in = ParameterIn.QUERY,
      description = "First UTC day, inclusive",
      schema = @Schema(type = "string", format = "date")),
  @Parameter(
      name = "to",
      in = ParameterIn.QUERY,
      description = "Last UTC day, inclusive",
      schema = @Schema(type = "string", format = "date")),
  @Parameter(
      name = "session",
      in = ParameterIn.QUERY,
      description = "Session id",
      schema = @Schema(type = "string")),
  @Parameter(
      name = "branch",
      in = ParameterIn.QUERY,
      description = "Git branch",
      schema = @Schema(type = "string")),
  @Parameter(
      name = "pattern",
      in = ParameterIn.QUERY,
      description = "Tool pattern name",
      schema = @Schema(type = "string")),
  @Parameter(
      name = "source",
      in = ParameterIn.QUERY,
      description = "'tool' leaves out the Bash heuristic",
      schema =
          @Schema(
              type = "string",
              allowableValues = {"all", "tool"},
              defaultValue = "all")),
  @Parameter(
      name = "includeSubagents",
      in = ParameterIn.QUERY,
      description = "Count the calls made by subagents",
      schema = @Schema(type = "boolean", defaultValue = "true"))
})
@interface FileFilterParameters {}
