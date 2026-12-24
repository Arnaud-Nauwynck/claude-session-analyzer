import type { HttpErrorResponse } from '@angular/common/http';
import type { DestroyRef } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import type {
  CellKeyDownEvent,
  IDatasource,
  IGetRowsParams,
  RowClickedEvent,
} from 'ag-grid-community';
import type { Observable, Subscription } from 'rxjs';
import { lastRowOf } from './grid-model';

export interface BlockSource<R> {
  /** Asks the server for one block. */
  fetch: (params: IGetRowsParams) => Observable<{ rows: R[]; lastRow: number }>;
  destroyRef: DestroyRef;
  /** A block arrived; `lastRow` is undefined while the server is still counting. */
  loaded?: (lastRow: number | undefined) => void;
  failed: (error: HttpErrorResponse) => void;
  /** Given each request, for a caller that cancels them. */
  requested?: (request: Subscription) => void;
}

/** The datasource of an infinite grid. */
export function infiniteDatasource<R>(source: BlockSource<R>): IDatasource {
  return {
    getRows: (params: IGetRowsParams) => {
      const request = source
        .fetch(params)
        .pipe(takeUntilDestroyed(source.destroyRef))
        .subscribe({
          next: (page) => {
            const lastRow = lastRowOf(page, params.startRow, params.endRow);
            source.loaded?.(lastRow);
            params.successCallback(page.rows, lastRow);
          },
          error: (e: HttpErrorResponse) => {
            source.failed(e);
            params.failCallback();
          },
        });
      source.requested?.(request);
    },
  };
}

/**
 * Whether the event opens its row: a click or Enter, outside the buttons, links and inputs of a
 * cell, which have their own action.
 */
export function opensRow(event: RowClickedEvent | CellKeyDownEvent): boolean {
  const dom = event.event;
  if (!event.data || (dom instanceof KeyboardEvent && dom.key !== 'Enter')) {
    return false;
  }
  return !(dom?.target instanceof Element && dom.target.closest('button, a, input'));
}

/** Saves a blob as a file of the browser. */
export function saveBlob(blob: Blob, fileName: string): void {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(blob);
  link.download = fileName;
  link.click();
  // Revoking at once can cancel the download in some browsers.
  setTimeout(() => URL.revokeObjectURL(link.href), 10_000);
}
