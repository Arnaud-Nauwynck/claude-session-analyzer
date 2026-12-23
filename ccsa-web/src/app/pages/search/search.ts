import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  input,
  linkedSignal,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router } from '@angular/router';
import {
  NgbNav,
  NgbNavContent,
  NgbNavItem,
  NgbNavLinkButton,
  NgbNavOutlet,
} from '@ng-bootstrap/ng-bootstrap';
import { AgGridAngular } from 'ag-grid-angular';
import type {
  CellKeyDownEvent,
  ColDef,
  IDatasource,
  IGetRowsParams,
  RowClickedEvent,
} from 'ag-grid-community';
import { SearchService } from '../../api/api/search.service';
import { formatInstant } from '../../grid/col-defs';
import { CACHE_BLOCK_SIZE, MAX_BLOCKS_IN_CACHE, lastRowOf } from '../../grid/grid-model';
import '../../grid/register-modules';
import { agGridTheme } from '../../theme/ag-theme';
import { ThemeService } from '../../theme/theme.service';
import { PromptHistory } from './prompt-history';
import { SnippetCell } from './snippet-cell';

/** One hit of `GET /search`. */
export type SearchHit = {
  readonly kind: 'PROMPT' | 'ASSISTANT' | 'COMMAND';
  readonly sessionId: string;
  readonly agentId?: string | null;
  readonly entryUuid: string;
  readonly toolUseId?: string | null;
  readonly project: string;
  readonly ts?: string | null;
  readonly snippet: string;
};

const KINDS: Readonly<Record<SearchHit['kind'], string>> = {
  PROMPT: 'Prompt',
  ASSISTANT: 'Assistant',
  COMMAND: 'Command',
};

/**
 * Full-text search (E16): the words are in the address, the hits come newest first, page by page,
 * and a hit opens its session timeline at the matching entry. A second tab looks up the same words
 * in the prompt history, which also has the prompts of sessions that are not indexed.
 */
@Component({
  selector: 'app-search',
  imports: [
    AgGridAngular,
    NgbNav,
    NgbNavContent,
    NgbNavItem,
    NgbNavLinkButton,
    NgbNavOutlet,
    PromptHistory,
  ],
  template: `
    <h1>Search</h1>
    <form
      class="d-flex gap-2 mb-2"
      role="search"
      (submit)="$event.preventDefault(); submit(words.value)"
    >
      <input
        #words
        type="search"
        name="q"
        class="form-control form-control-sm"
        aria-label="Words to search"
        [placeholder]="
          history() ? 'Text in the prompt history' : 'Words in prompts, assistant text and commands'
        "
        [value]="query()"
      />
      <button type="submit" class="btn btn-sm btn-primary">Search</button>
    </form>
    <ul
      ngbNav
      #nav="ngbNav"
      class="nav-tabs mb-2"
      [activeId]="history() ? 'history' : 'sessions'"
      (activeIdChange)="show($event)"
    >
      <li ngbNavItem="sessions">
        <button ngbNavLink type="button">Sessions</button>
        <ng-template ngbNavContent>
          @if (error()) {
            <div class="alert alert-warning py-1" role="alert">{{ error() }}</div>
          }
          @if (total() === 0) {
            <p class="text-body-secondary empty-state" role="status">Nothing matches.</p>
          }
          <!-- A new search starts a new grid, at its top. -->
          @for (run of [source()]; track run) {
            @if (run) {
              <ag-grid-angular
                style="height: 70vh"
                data-testid="search-hits"
                [theme]="gridTheme()"
                [columnDefs]="columns"
                [defaultColDef]="defaultColDef"
                rowModelType="infinite"
                [datasource]="run"
                [rowHeight]="64"
                [cacheBlockSize]="blockSize"
                [maxBlocksInCache]="maxBlocks"
                (rowClicked)="open($event)"
                (cellKeyDown)="open($any($event))"
              />
            }
          }
        </ng-template>
      </li>
      <li ngbNavItem="history">
        <button ngbNavLink type="button">Prompt history</button>
        <ng-template ngbNavContent>
          <app-prompt-history [q]="query()" [run]="runs()" />
        </ng-template>
      </li>
    </ul>
    <div [ngbNavOutlet]="nav"></div>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SearchPage {
  /** The query parameter. */
  readonly q = input<string>();
  /** The tab parameter: `history` for the prompt history. */
  readonly tab = input<string>();

  private readonly searchApi = inject(SearchService);
  private readonly router = inject(Router);
  private readonly theme = inject(ThemeService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly query = computed(() => this.q()?.trim() ?? '');
  protected readonly history = computed(() => this.tab() === 'history');
  protected readonly gridTheme = computed(() => agGridTheme(this.theme.mode()));
  /** Changed to run the same words again. */
  protected readonly runs = signal(0);
  protected readonly source = computed(() => {
    this.runs();
    const q = this.query();
    return q ? this.datasource(q) : null;
  });
  /** The number of hits, once the last page is known. */
  protected readonly total = linkedSignal<unknown, number | null>({
    source: this.source,
    computation: () => null,
  });
  protected readonly error = linkedSignal<unknown, string>({
    source: this.source,
    computation: () => '',
  });

  protected readonly blockSize = CACHE_BLOCK_SIZE;
  protected readonly maxBlocks = MAX_BLOCKS_IN_CACHE;
  /** The server neither sorts nor filters hits. */
  protected readonly defaultColDef: ColDef = { resizable: true, sortable: false };
  protected readonly columns: ColDef<SearchHit>[] = [
    {
      field: 'ts',
      headerName: 'Time (UTC)',
      width: 180,
      valueFormatter: ({ value }) => formatInstant(value),
    },
    {
      field: 'kind',
      headerName: 'Kind',
      width: 110,
      valueFormatter: ({ value }) => KINDS[value as SearchHit['kind']] ?? '',
    },
    {
      field: 'snippet',
      headerName: 'Match',
      flex: 1,
      minWidth: 320,
      cellRenderer: SnippetCell,
    },
    { field: 'agentId', headerName: 'Subagent', width: 120 },
    { field: 'project', headerName: 'Project', width: 180, tooltipField: 'project' },
    { field: 'sessionId', headerName: 'Session', width: 140, tooltipField: 'sessionId' },
  ];

  protected submit(words: string): void {
    const q = words.trim();
    if (q === this.query()) {
      this.runs.update((n) => n + 1);
    } else {
      this.navigate(q, this.history());
    }
  }

  protected show(tab: string): void {
    this.navigate(this.query(), tab === 'history');
  }

  private navigate(q: string, history: boolean): void {
    void this.router.navigate(['/search'], {
      queryParams: { ...(q ? { q } : {}), ...(history ? { tab: 'history' } : {}) },
    });
  }

  private datasource(q: string): IDatasource {
    return {
      getRows: (params: IGetRowsParams) => {
        const { startRow, endRow } = params;
        this.searchApi
          .search({ q, startRow, endRow })
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe({
            next: (found) => {
              const page = found as { rows: SearchHit[]; lastRow: number };
              const lastRow = lastRowOf(page, startRow, endRow);
              this.error.set('');
              if (lastRow !== undefined && lastRow >= 0) {
                this.total.set(lastRow);
              }
              params.successCallback(page.rows, lastRow);
            },
            error: (e: HttpErrorResponse) => {
              this.error.set(`The search failed (${e.status}).`);
              params.failCallback();
            },
          });
      },
    };
  }

  protected open(event: RowClickedEvent<SearchHit> | CellKeyDownEvent<SearchHit>): void {
    const key = event.event;
    const hit = event.data;
    if (!hit || (key instanceof KeyboardEvent && key.key !== 'Enter')) {
      return;
    }
    void this.router.navigate(['/sessions', hit.sessionId, 'timeline'], {
      queryParams: {
        entry: hit.entryUuid,
        ...(hit.toolUseId ? { tool: hit.toolUseId } : {}),
        ...(hit.agentId ? { agent: hit.agentId } : {}),
      },
    });
  }
}
