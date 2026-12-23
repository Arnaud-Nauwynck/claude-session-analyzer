import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { AllCommunityModule, GridApi, ModuleRegistry, getGridApi } from 'ag-grid-community';
import { BASE_PATH } from '../api/variables';
import { GRID_STATE_PREFIX } from './column-state';
import { ExtractGrid } from './extract-grid';
import { E01_SCHEMA, E03_SCHEMA } from './testing/schemas';

ModuleRegistry.registerModules([AllCommunityModule]);

const E03_ROW = {
  toolUseId: 't1',
  sessionId: 's1',
  agentId: null,
  entryUuid: 'abcdef12-0000',
  tool: 'Read',
  status: 'ERROR',
  latencyMs: 2500,
  filePath: '/home/x/repo/src/A.java',
  repoRelativePath: 'src/A.java',
};

let http: HttpTestingController;

const element = (f: ComponentFixture<unknown>) => f.nativeElement as HTMLElement;

/** Waits until the component and the (timer-driven) grid have caught up. */
async function settle(f: ComponentFixture<unknown>): Promise<void> {
  for (let i = 0; i < 3; i++) {
    f.detectChanges();
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
}

async function take(f: ComponentFixture<unknown>, url: string): Promise<TestRequest> {
  let found: TestRequest[] = [];
  await vi.waitFor(() => {
    f.detectChanges();
    found = http.match((r) => r.url === url);
    expect(found.length).toBe(1);
  });
  return found[0];
}

function grid(f: ComponentFixture<unknown>): GridApi {
  return getGridApi(element(f).querySelector('ag-grid-angular')!)!;
}

async function create(
  inputs: Record<string, unknown>,
  schema: object[],
  redaction = true,
): Promise<ComponentFixture<ExtractGrid>> {
  const fixture = TestBed.createComponent(ExtractGrid);
  for (const [name, value] of Object.entries(inputs)) {
    fixture.componentRef.setInput(name, value);
  }
  (await take(fixture, '/api/v1/settings')).flush({ redaction: { enabled: redaction } });
  (await take(fixture, `/api/v1${inputs['schemaUrl']}`)).flush(schema);
  await settle(fixture);
  return fixture;
}

const e03 = {
  gridId: 'e03',
  endpoint: '/extracts/E03/query',
  schemaUrl: '/extracts/E03/schema',
};

describe('ExtractGrid', () => {
  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: BASE_PATH, useValue: '' },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  it('pages E03 rows from the endpoint and renders them', async () => {
    const f = await create(e03, E03_SCHEMA);
    const request = await take(f, '/api/v1/extracts/E03/query');
    expect(request.request.method).toBe('POST');
    expect(request.request.params.get('includeSubagents')).toBe('true');
    expect(request.request.body).toEqual({
      startRow: 0,
      endRow: 100,
      sortModel: [],
      filterModel: {},
    });
    request.flush({ rows: [E03_ROW], lastRow: 1 });
    await settle(f);

    const cell = (id: string) => element(f).querySelector(`.ag-cell[col-id="${id}"]`);
    await vi.waitFor(() => expect(cell('tool')?.textContent).toContain('Read'));
    expect(cell('status')?.querySelector('[data-status="error"]')).not.toBeNull();
    expect(cell('latencyMs')?.textContent).toContain('2.5 s');
    expect(cell('filePath')?.querySelector('.text')?.textContent).toBe('src/A.java');
    expect(cell('filePath')?.querySelector('.text')?.getAttribute('title')).toBe(E03_ROW.filePath);
    expect(grid(f).getDisplayedRowCount()).toBe(1);
    // The loaded-rows CSV has the values, not the formatted text.
    const csv = grid(f).getDataAsCsv({ shouldRowBeSkipped: (p) => !p.node.data });
    expect(csv).toContain('"Read"');
    expect(csv).toContain('"2500"');

    cell('entryUuid')!.querySelector('button')!.click();
    const entry = await take(f, '/api/v1/sessions/s1/entries/abcdef12-0000');
    entry.flush('{"type":"assistant"}');
    await settle(f);
    expect(element(f).querySelector('app-raw-entry-panel')).not.toBeNull();
  });

  it('pages E01 sessions, without the subagent toggle', async () => {
    const f = await create(
      { gridId: 'sessions', endpoint: '/sessions/query', schemaUrl: '/extracts/E01/schema' },
      E01_SCHEMA,
    );
    (await take(f, '/api/v1/sessions/query')).flush({
      rows: [{ sessionId: 's1', project: 'demo', turns: 3 }],
      lastRow: -1,
    });
    await settle(f);
    await vi.waitFor(() =>
      expect(element(f).querySelector('.ag-cell[col-id="project"]')?.textContent).toContain('demo'),
    );
    expect(grid(f).getDisplayedRowCount()).toBe(1);
    expect(element(f).querySelector('.subagents')).toBeNull();
  });

  it('asks again with the sort, filter and subagent choice, and stores the state', async () => {
    const f = await create(e03, E03_SCHEMA);
    (await take(f, '/api/v1/extracts/E03/query')).flush({ rows: [E03_ROW], lastRow: 1 });
    await settle(f);

    grid(f).applyColumnState({ state: [{ colId: 'ts', sort: 'desc' }] });
    grid(f).setFilterModel({ tool: { filterType: 'text', type: 'equals', filter: 'Bash' } });
    await settle(f);
    const requests = http.match((r) => r.url === '/api/v1/extracts/E03/query');
    const last = requests.at(-1)!;
    expect(last.request.body.sortModel).toEqual([{ colId: 'ts', sort: 'desc' }]);
    expect(last.request.body.filterModel.tool.filter).toBe('Bash');
    requests.forEach((r) => r.flush({ rows: [], lastRow: 0 }));

    const stored = JSON.parse(localStorage.getItem(GRID_STATE_PREFIX + 'e03')!);
    expect(stored.filters.tool.filter).toBe('Bash');
    expect(stored.columns.find((c: { colId: string }) => c.colId === 'ts').sort).toBe('desc');

    element(f).querySelector<HTMLInputElement>('.subagents')!.click();
    const again = await take(f, '/api/v1/extracts/E03/query');
    expect(again.request.params.get('includeSubagents')).toBe('false');
  });

  it('restores stored state into the first request, and reset forgets it', async () => {
    localStorage.setItem(
      GRID_STATE_PREFIX + 'e03',
      JSON.stringify({
        columns: [{ colId: 'tool', width: 333, sort: 'asc', sortIndex: 0 }],
        filters: { tool: { filterType: 'text', type: 'contains', filter: 'ea' } },
      }),
    );
    const f = await create(e03, E03_SCHEMA);
    const first = await take(f, '/api/v1/extracts/E03/query');
    expect(first.request.body.sortModel).toEqual([{ colId: 'tool', sort: 'asc' }]);
    expect(first.request.body.filterModel.tool.filter).toBe('ea');
    first.flush({ rows: [], lastRow: 0 });
    expect(grid(f).getColumnState()[0]).toMatchObject({ colId: 'tool', width: 333 });

    element(f).querySelector<HTMLButtonElement>('.reset')!.click();
    await settle(f);
    expect(grid(f).getFilterModel()).toEqual({});
    expect(
      grid(f)
        .getColumnState()
        .some((c) => c.sort),
    ).toBe(false);
  });

  it('exports all rows with the current filters, after warning when unredacted', async () => {
    const f = await create(e03, E03_SCHEMA, false);
    (await take(f, '/api/v1/extracts/E03/query')).flush({ rows: [], lastRow: 0 });
    expect(element(f).textContent).toContain('redaction is not active');
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    const button = element(f).querySelector<HTMLButtonElement>('.export-all')!;
    button.click();
    expect(http.match((r) => r.url.endsWith('/export'))).toEqual([]);

    confirm.mockReturnValue(true);
    URL.createObjectURL = vi.fn(() => 'blob:x');
    URL.revokeObjectURL = vi.fn();
    const clicked = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
    button.click();
    const request = await take(f, '/api/v1/extracts/E03/export');
    expect(request.request.method).toBe('POST');
    expect(request.request.params.get('format')).toBe('csv');
    expect(request.request.body).toEqual({ sortModel: [], filterModel: {} });
    request.flush(new Blob(['a']));
    expect(clicked).toHaveBeenCalled();
    vi.restoreAllMocks();
  });

  const VIEW = {
    id: 1,
    gridId: 'e03',
    name: 'errors',
    isDefault: false,
    state: {
      columnState: [{ colId: 'tool', width: 321, sort: 'desc', sortIndex: 0, hide: false }],
      filterModel: { tool: { filterType: 'text', type: 'contains', filter: 'ea' } },
      groupBy: [],
    },
  };

  /** The pending views request, which the toolbar sends on start and after each change. */
  async function takeViews(f: ComponentFixture<unknown>, views: object[]): Promise<void> {
    const request = await take(f, '/api/v1/views');
    expect(request.request.params.get('gridId')).toBe('e03');
    request.flush(views);
    await settle(f);
  }

  async function menu(f: ComponentFixture<unknown>, item: string): Promise<void> {
    element(f).querySelector<HTMLButtonElement>('.views')!.click();
    await settle(f);
    element(f).querySelector<HTMLButtonElement>(item)!.click();
    await settle(f);
  }

  function expectViewApplied(f: ComponentFixture<unknown>): void {
    expect(grid(f).getFilterModel()['tool']?.filter).toBe('ea');
    expect(grid(f).getColumnState()[0]).toMatchObject({ colId: 'tool', width: 321, sort: 'desc' });
  }

  it('saves the grid state as a view and applies a chosen view', async () => {
    const f = await create(e03, E03_SCHEMA);
    (await take(f, '/api/v1/extracts/E03/query')).flush({ rows: [], lastRow: 0 });
    await takeViews(f, []);
    grid(f).applyColumnState({ state: [{ colId: 'ts', sort: 'asc' }] });

    await menu(f, '.save-as');
    const name = document.querySelector<HTMLInputElement>('.view-name')!;
    name.value = ' mine ';
    name.form!.requestSubmit();
    const created = await take(f, '/api/v1/views');
    expect(created.request.method).toBe('POST');
    expect(created.request.body).toMatchObject({ gridId: 'e03', name: 'mine' });
    expect(
      created.request.body.state.columnState.find((c: { colId: string }) => c.colId === 'ts').sort,
    ).toBe('asc');
    created.flush(VIEW);
    await takeViews(f, [VIEW]);

    await menu(f, '.view');
    expectViewApplied(f);
  });

  it('applies the default view over the stored state, then changes and deletes it', async () => {
    localStorage.setItem(
      GRID_STATE_PREFIX + 'e03',
      JSON.stringify({ columns: [{ colId: 'tool', width: 111 }], filters: {} }),
    );
    const f = await create(e03, E03_SCHEMA);
    await takeViews(f, [{ ...VIEW, isDefault: true }]);
    await vi.waitFor(() => expectViewApplied(f));

    await menu(f, '.set-default');
    const update = await take(f, '/api/v1/views/1');
    expect(update.request.method).toBe('PUT');
    expect(update.request.body).toMatchObject({ name: 'errors', isDefault: false });
    update.flush(VIEW);
    await takeViews(f, [VIEW]);

    vi.spyOn(window, 'confirm').mockReturnValue(true);
    await menu(f, '.delete');
    const remove = await take(f, '/api/v1/views/1');
    expect(remove.request.method).toBe('DELETE');
    remove.flush(null);
    await takeViews(f, []);
    vi.restoreAllMocks();
  });

  it('keeps the stored state when the views cannot be loaded', async () => {
    localStorage.setItem(
      GRID_STATE_PREFIX + 'e03',
      JSON.stringify({ columns: [{ colId: 'tool', width: 111 }], filters: {} }),
    );
    const f = await create(e03, E03_SCHEMA);
    (await take(f, '/api/v1/views')).flush('', { status: 500, statusText: 'Server Error' });
    await settle(f);
    expect(grid(f).getColumnState()[0]).toMatchObject({ colId: 'tool', width: 111 });
  });

  it('loads a session tab whole, with a quick filter and a scoped export', async () => {
    const f = await create(
      {
        gridId: 'session-tools',
        endpoint: '/sessions/s1/extracts/E03',
        schemaUrl: '/extracts/E03/schema',
        rowModel: 'clientSide',
      },
      E03_SCHEMA,
    );
    (await take(f, '/api/v1/sessions/s1/extracts/E03')).flush({
      rows: [
        E03_ROW,
        { ...E03_ROW, toolUseId: 't2', tool: 'Bash', filePath: null, repoRelativePath: null },
      ],
      truncated: false,
    });
    await settle(f);
    expect(grid(f).getDisplayedRowCount()).toBe(2);

    const quick = element(f).querySelector<HTMLInputElement>('.quick-filter')!;
    quick.value = 'bash';
    quick.dispatchEvent(new Event('input'));
    await settle(f);
    expect(grid(f).getDisplayedRowCount()).toBe(1);

    element(f).querySelector<HTMLButtonElement>('.export-all')!.click();
    const request = await take(f, '/api/v1/extracts/E03/export');
    expect(request.request.body.filterModel.sessionId.filter).toBe('s1');
  });
});
