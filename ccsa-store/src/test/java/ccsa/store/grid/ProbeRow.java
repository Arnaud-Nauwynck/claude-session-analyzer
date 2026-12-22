package ccsa.store.grid;

import static ccsa.core.schema.Aggregation.AVG;
import static ccsa.core.schema.Aggregation.COUNT;
import static ccsa.core.schema.Aggregation.MAX;
import static ccsa.core.schema.Aggregation.MIN;
import static ccsa.core.schema.Aggregation.P95;
import static ccsa.core.schema.Aggregation.SUM;

import ccsa.core.schema.Column;
import java.time.Instant;

/** Row record for the grid tests; stored in the {@code probe} table created by the tests. */
public record ProbeRow(
    @Column(groupable = true) String grp,
    String name,
    @Column(
            groupable = true,
            aggs = {SUM, AVG, MIN, MAX, COUNT, P95})
        Long qty,
    @Column(aggs = {AVG, MAX}) Double ratio,
    @Column(groupable = true) Boolean ok,
    Instant ts) {}
