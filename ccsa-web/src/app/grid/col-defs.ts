/** AG Grid column definitions built from an extract's `/schema`. */
import type { ColDef } from 'ag-grid-community';
import { CommandCell, PathCell, RawEntryCell, StatusCell } from './cell-renderers';
import type { ColumnDef, FilterModel } from './grid-model';
import type { MultiSelectFilterParams } from './multi-select-filter';

export interface ColDefOptions {
  /** Group keys of an aggregated server view; the columns then are keys, aggregates and count. */
  readonly groupBy?: readonly string[];
  /** Columns the caller has already filtered: the user cannot filter them again. */
  readonly fixedFilters?: FilterModel;
  /** Opens the raw entry panel. */
  readonly openRawEntry?: (sessionId: string, entryUuid: string) => void;
  /** The custom multi-select filter; without it, enum columns filter as text. */
  readonly multiFilter?: unknown;
  /** `/extracts/{id}/values`, where the multi-select filter gets its values. */
  readonly valuesUrl?: string;
  /** Rows are filtered in the browser, not by the server. */
  readonly clientSide?: boolean;
}

/** Absolute path column -> the column holding the same path relative to the repository. */
const RELATIVE_OF: Readonly<Record<string, string>> = {
  filePath: 'repoRelativePath',
  absPath: 'repoRelPath',
};
const PATH_COLUMNS = new Set([
  ...Object.keys(RELATIVE_OF),
  ...Object.values(RELATIVE_OF),
  'cwd',
  'repoRoot',
  'resultFile',
]);

/** The operators `GridQueryTranslator` knows. */
const TEXT_OPTIONS = [
  'contains',
  'notContains',
  'equals',
  'notEqual',
  'startsWith',
  'endsWith',
  'blank',
  'notBlank',
];
const NUMBER_OPTIONS = [
  'equals',
  'notEqual',
  'lessThan',
  'lessThanOrEqual',
  'greaterThan',
  'greaterThanOrEqual',
  'inRange',
  'blank',
  'notBlank',
];
const DATE_OPTIONS = [
  'equals',
  'notEqual',
  'lessThan',
  'greaterThan',
  'inRange',
  'blank',
  'notBlank',
];

const integers = new Intl.NumberFormat('en-US');

export function formatCount(value: unknown): string {
  return typeof value === 'number' ? integers.format(value) : '';
}

export function formatDuration(value: unknown): string {
  if (typeof value !== 'number') {
    return '';
  }
  if (value < 1000) {
    return `${Math.round(value)} ms`;
  }
  if (value < 60_000) {
    return `${(value / 1000).toFixed(1)} s`;
  }
  const seconds = Math.round(value / 1000);
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  return h ? `${h} h ${m} min` : `${m} min ${seconds % 60} s`;
}

/** `2026-01-02T03:04:05.678Z` -> `2026-01-02 03:04:05`: UTC, as date filters compare. */
export function formatInstant(value: unknown): string {
  return typeof value === 'string' ? value.slice(0, 19).replace('T', ' ') : '';
}

/** A right-aligned column of a counter, as the file grids show them. */
export function counterColumn(field: string, headerName: string): ColDef {
  return {
    colId: field,
    field,
    headerName,
    type: 'rightAligned',
    valueFormatter: (p) => formatCount(p.value),
    width: 115,
  };
}

/** `inputTokens` -> `Input tokens`. */
export function headerName(name: string): string {
  const words = name
    .replace(/_/g, ' ')
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .toLowerCase();
  return words.charAt(0).toUpperCase() + words.slice(1);
}

/** The listed columns first, in that order, and shown; the others after them, hidden. */
export function arrangeColumns(defs: ColDef[], shown: readonly string[]): ColDef[] {
  if (!shown.length) {
    return defs;
  }
  const byId = new Map(defs.map((d) => [d.colId!, d]));
  const listed = shown.flatMap((id) => {
    const def = byId.get(id);
    return def ? [{ ...def, hide: false }] : [];
  });
  const rest = defs.filter((d) => !shown.includes(d.colId!)).map((d) => ({ ...d, hide: true }));
  return [...listed, ...rest];
}

/** Client-side date filtering by UTC day, the rule the server applies. */
export function compareDay(filterDay: Date, value: unknown): number {
  const pad = (n: number) => String(n).padStart(2, '0');
  const day = `${filterDay.getFullYear()}-${pad(filterDay.getMonth() + 1)}-${pad(filterDay.getDate())}`;
  const cell = typeof value === 'string' ? value.slice(0, 10) : '';
  return cell < day ? -1 : cell > day ? 1 : 0;
}

function filterOf(column: ColumnDef, options: ColDefOptions): Partial<ColDef> {
  const filter = (component: unknown, filterParams?: object): Partial<ColDef> => ({
    filter: component,
    filterParams,
  });
  switch (column.filterType) {
    case 'TEXT':
      return filter('agTextColumnFilter', { filterOptions: TEXT_OPTIONS });
    case 'NUMBER':
      return filter('agNumberColumnFilter', {
        filterOptions: NUMBER_OPTIONS,
        inRangeInclusive: true,
      });
    case 'DATE':
      return filter('agDateColumnFilter', {
        filterOptions: DATE_OPTIONS,
        inRangeInclusive: true,
        ...(options.clientSide ? { comparator: compareDay } : {}),
      });
    case 'MULTI':
      if (options.multiFilter) {
        const params: MultiSelectFilterParams = {
          valuesUrl: `${options.valuesUrl}/${column.name}`,
          boolean: column.kind === 'BOOL',
        };
        return filter(options.multiFilter, params);
      }
      // The server takes a text filter on enums, but not on booleans.
      return column.kind === 'ENUM'
        ? filter('agTextColumnFilter', { filterOptions: TEXT_OPTIONS })
        : filter(false);
    default:
      return filter(false);
  }
}

function rendererOf(
  column: ColumnDef,
  names: ReadonlySet<string>,
  options: ColDefOptions,
): Partial<ColDef> {
  const name = column.name ?? '';
  if (PATH_COLUMNS.has(name)) {
    const relative = RELATIVE_OF[name];
    const absolute = Object.keys(RELATIVE_OF).find((k) => RELATIVE_OF[k] === name);
    return {
      cellRenderer: PathCell,
      cellRendererParams: {
        absoluteField: absolute && names.has(absolute) ? absolute : undefined,
        relativeField: relative && names.has(relative) ? relative : undefined,
      },
      // The absolute column already shows the relative text.
      ...(absolute && names.has(absolute) ? { hide: true } : {}),
    };
  }
  if (name === 'status') {
    return { cellRenderer: StatusCell };
  }
  if (name === 'command') {
    return { cellRenderer: CommandCell };
  }
  if (name === 'entryUuid' && names.has('sessionId') && options.openRawEntry) {
    return { cellRenderer: RawEntryCell, cellRendererParams: { open: options.openRawEntry } };
  }
  return {};
}

function formatterOf(column: ColumnDef): ((value: unknown) => string) | null {
  const name = column.name ?? '';
  if (column.kind === 'DURATION' || /Ms$/.test(name)) {
    return formatDuration;
  }
  if (/tokens$/i.test(name)) {
    return formatCount;
  }
  switch (column.kind) {
    case 'INSTANT':
      return formatInstant;
    case 'JSON':
      return (v) => (v == null ? '' : typeof v === 'string' ? v : JSON.stringify(v));
    case 'STRING_ARRAY':
      return (v) => (Array.isArray(v) ? v.join(', ') : '');
    default:
      return null;
  }
}

const NUMERIC = new Set(['INT', 'LONG', 'DOUBLE', 'DURATION']);

function colDef(column: ColumnDef, names: ReadonlySet<string>, options: ColDefOptions): ColDef {
  const name = column.name ?? '';
  const format = formatterOf(column);
  return {
    colId: name,
    field: name,
    headerName: headerName(name),
    headerTooltip: column.description || undefined,
    hide: column.hidden ?? false,
    sortable: column.sortable ?? false,
    ...(NUMERIC.has(column.kind ?? '') ? { type: 'rightAligned' } : {}),
    ...(format ? { valueFormatter: (p) => format(p.value) } : {}),
    ...filterOf(column, options),
    ...(options.fixedFilters?.[name] ? { filter: false } : {}),
    ...rendererOf(column, names, options),
  };
}

export function buildColDefs(schema: readonly ColumnDef[], options: ColDefOptions = {}): ColDef[] {
  const byName = new Map(schema.map((c) => [c.name ?? '', c]));
  const groupBy = options.groupBy ?? [];
  if (!groupBy.length) {
    const names = new Set(byName.keys());
    return schema.map((c) => colDef(c, names, options));
  }

  const keys = new Set(groupBy);
  const out: ColDef[] = groupBy.flatMap((key) => {
    const column = byName.get(key);
    return column ? [{ ...colDef(column, keys, options), hide: false }] : [];
  });
  const aggregate = (colId: string, title: string, format: (v: unknown) => string): ColDef => ({
    colId,
    field: colId,
    headerName: title,
    sortable: true,
    filter: false,
    type: 'rightAligned',
    valueFormatter: (p) => format(p.value),
  });
  for (const column of schema) {
    for (const agg of column.aggregations ?? []) {
      // The server names them `<colId>_<agg>`.
      const colId = `${column.name}_${agg.toLowerCase()}`;
      const format =
        agg !== 'COUNT' && /Ms$/.test(column.name ?? '') ? formatDuration : formatCount;
      out.push(aggregate(colId, `${headerName(column.name ?? '')} (${agg.toLowerCase()})`, format));
    }
  }
  out.push(aggregate('count', 'Count', formatCount));
  return out;
}
