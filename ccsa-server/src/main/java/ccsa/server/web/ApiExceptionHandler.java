package ccsa.server.web;

import ccsa.core.pattern.PatternException;
import ccsa.core.pattern.PatternFileException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Translates invalid input (an {@link IllegalArgumentException} from a query or a parser) into an
 * RFC 9457 Problem Details 400 response. Framework errors (bad path or query types, unreadable
 * bodies) are already Problem Details through {@code spring.mvc.problemdetails.enabled}.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

  /** Each error names its pattern and the position in the expression (-1 when unknown). */
  @ExceptionHandler(PatternException.class)
  ProblemDetail invalidPattern(PatternException e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    p.setProperty("errors", e.errors());
    return p;
  }

  @ExceptionHandler(PatternFileException.class)
  ProblemDetail invalidPatternFile(PatternFileException e) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    p.setProperty("errors", e.errors());
    return p;
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ProblemDetail badRequest(IllegalArgumentException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
  }
}
