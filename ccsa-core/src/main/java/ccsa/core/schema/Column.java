package ccsa.core.schema;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Describes a record component of an extract row. Unannotated components get defaults: camelCase
 * name from the component, kind inferred from the Java type, filter inferred from the kind, not
 * groupable, no aggregations, visible.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.RECORD_COMPONENT, ElementType.FIELD, ElementType.METHOD})
public @interface Column {

  /** JSON / column name; empty means the component name. */
  String name() default "";

  /** Store a {@code String} as TEXT (long text) rather than STRING. */
  boolean text() default false;

  /** Filter widget; {@link FilterType#AUTO} infers it from the kind. */
  FilterType filter() default FilterType.AUTO;

  boolean groupable() default false;

  Aggregation[] aggs() default {};

  boolean hidden() default false;

  String description() default "";
}
