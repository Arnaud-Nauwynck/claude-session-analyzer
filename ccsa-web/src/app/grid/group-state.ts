/**
 * The state of a grouped grid as the URL holds it: `?groupBy=tool,status` names the levels,
 * `&drill=["Read"]` the group keys opened so far, one per level. Kept free of Angular.
 */
import type { FilterModel, GridFilter } from './grid-model';

export type GroupKey = string | number | boolean | null;

export interface GroupState {
  /** The columns to group by, outermost first. */
  readonly groupBy: readonly string[];
  /** The key of the opened group of each of the first levels; never longer than `groupBy`. */
  readonly drill: readonly GroupKey[];
}

const isKey = (v: unknown): v is GroupKey =>
  v === null || ['string', 'number', 'boolean'].includes(typeof v);

function parseDrill(text: string | null): GroupKey[] {
  try {
    const value: unknown = JSON.parse(text ?? '[]');
    return Array.isArray(value) && value.every(isKey) ? value : [];
  } catch {
    return []; // a damaged address shows the top level
  }
}

/**
 * Reads the query parameters. Columns not in `groupable` (once that is known) and repeats are
 * dropped, and with them the drill keys from that level on.
 */
export function parseGroupState(
  groupBy: string | null,
  drill: string | null,
  groupable?: ReadonlySet<string>,
): GroupState {
  const named = (groupBy ?? '').split(',').filter(Boolean);
  const valid = named.filter(
    (name, i) => named.indexOf(name) === i && (!groupable || groupable.has(name)),
  );
  return keepDrill({ groupBy: named, drill: parseDrill(drill) }, valid);
}

/** The state after the levels change: the keys of the unchanged outer levels stay opened. */
export function keepDrill(state: GroupState, groupBy: readonly string[]): GroupState {
  let depth = 0;
  while (depth < state.drill.length && depth < groupBy.length) {
    if (groupBy[depth] !== state.groupBy[depth]) {
      break;
    }
    depth++;
  }
  return { groupBy, drill: state.drill.slice(0, depth) };
}

/** The query parameters of a state; null removes one. */
export function groupQueryParams(state: GroupState): Record<'groupBy' | 'drill', string | null> {
  return {
    groupBy: state.groupBy.join(',') || null,
    drill: state.drill.length ? JSON.stringify(state.drill) : null,
  };
}

/**
 * The filters that restrict the rows to the opened group. A value list matches exactly (a text
 * filter would ignore case) and, holding null, matches the rows without a value.
 */
export function drillFilters(state: GroupState): FilterModel {
  const out: Record<string, GridFilter> = {};
  state.drill.forEach((key, i) => {
    out[state.groupBy[i]] = { filterType: 'multi', values: [key] };
  });
  return out;
}
