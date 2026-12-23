import type { ColumnState, GridApi } from 'ag-grid-community';

/** localStorage key prefix; the grid id follows. */
export const GRID_STATE_PREFIX = 'ccsa.grid.';

export interface StoredState {
  readonly columns: ColumnState[];
  readonly filters: Record<string, unknown>;
}

function read(key: string): StoredState | null {
  try {
    const value = JSON.parse(localStorage.getItem(GRID_STATE_PREFIX + key) ?? 'null');
    return value && Array.isArray(value.columns) ? (value as StoredState) : null;
  } catch {
    return null; // storage disabled or the entry is damaged: start from the defaults
  }
}

/** Applies the stored order, widths, visibility, sort and filters of a grid, if any. */
export function restoreState(api: GridApi, key: string): void {
  const state = read(key);
  if (state) {
    applyState(api, state);
  }
}

export function applyState(api: GridApi, state: StoredState): void {
  api.applyColumnState({ state: [...state.columns], applyOrder: true });
  api.setFilterModel(state.filters);
}

export function saveState(api: GridApi, key: string): void {
  const state: StoredState = {
    columns: api.getColumnState(),
    filters: api.getFilterModel(),
  };
  try {
    localStorage.setItem(GRID_STATE_PREFIX + key, JSON.stringify(state));
  } catch {
    // storage disabled or full: the layout is simply not remembered
  }
}

export function resetState(api: GridApi, key: string): void {
  api.resetColumnState();
  api.setFilterModel(null);
  try {
    localStorage.removeItem(GRID_STATE_PREFIX + key);
  } catch {
    // storage disabled: nothing was stored
  }
}
