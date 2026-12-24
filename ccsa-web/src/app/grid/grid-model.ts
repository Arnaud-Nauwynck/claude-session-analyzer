/**
 * The wire side of the extract grids: column schema, grid request and response, as the server
 * reads and writes them. Kept free of Angular and of the grid.
 */
import type { ColumnDef } from '../api/model/column-def';
import type { GridRequest as ApiGridRequest } from '../api/model/grid-request';

export type { ColumnDef };

export const CACHE_BLOCK_SIZE = 100;
export const MAX_BLOCKS_IN_CACHE = 50;

export type Row = Record<string, unknown>;

/** A filter as AG Grid builds it and `GridRequest.Filter` on the server reads it. */
export interface GridFilter {
  readonly filterType?: string;
  readonly type?: string;
  readonly filter?: unknown;
  readonly filterTo?: unknown;
  readonly dateFrom?: string | null;
  readonly dateTo?: string | null;
  readonly values?: readonly unknown[];
  readonly operator?: string;
  readonly conditions?: readonly GridFilter[];
}

export type FilterModel = Readonly<Record<string, GridFilter>>;

export interface SortItem {
  readonly colId: string;
  readonly sort: 'asc' | 'desc';
}

export interface GridRequest {
  readonly startRow?: number;
  readonly endRow?: number;
  readonly sortModel: readonly SortItem[];
  readonly filterModel: FilterModel;
  readonly groupBy?: readonly string[];
}

/** The request as the generated client types it, which is looser and has mutable arrays. */
export const toApiRequest = (request: GridRequest): ApiGridRequest =>
  request as unknown as ApiGridRequest;

export interface RowsPage {
  readonly rows: Row[];
  readonly lastRow: number;
}

/**
 * AG Grid writes date filter operands as `yyyy-MM-dd HH:mm:ss`; the server takes a day
 * (`yyyy-MM-dd`) and rejects the time part.
 */
function toServerFilter(filter: GridFilter): GridFilter {
  const day = (value: string | null | undefined) => value?.slice(0, 10);
  return {
    ...filter,
    ...(filter.dateFrom != null ? { dateFrom: day(filter.dateFrom) } : {}),
    ...(filter.dateTo != null ? { dateTo: day(filter.dateTo) } : {}),
    ...(filter.conditions ? { conditions: filter.conditions.map(toServerFilter) } : {}),
  };
}

/** The user's filter model plus the caller's fixed filters, which win on the same column. */
export function toServerFilterModel(user: object | null, fixed: FilterModel = {}): FilterModel {
  const out: Record<string, GridFilter> = {};
  for (const [colId, filter] of Object.entries((user ?? {}) as FilterModel)) {
    out[colId] = toServerFilter(filter);
  }
  return { ...out, ...fixed };
}

/**
 * What the grid is told about the total: the server's count, or, while the server is still
 * counting (-1), the end of the data if this block came back short, else unknown.
 */
export function lastRowOf(
  page: { readonly rows: readonly unknown[]; readonly lastRow: number },
  startRow: number,
  endRow: number,
): number | undefined {
  if (page.lastRow >= 0) {
    return page.lastRow;
  }
  return page.rows.length < endRow - startRow ? startRow + page.rows.length : undefined;
}
