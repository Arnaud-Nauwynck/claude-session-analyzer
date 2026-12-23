import { Location } from '@angular/common';
import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { AllCommunityModule, ModuleRegistry } from 'ag-grid-community';
import { BASE_PATH } from '../api/variables';
import { drillFilters, keepDrill, parseGroupState } from './group-state';
import { GroupedGrid } from './grouped-grid';
import { E03_SCHEMA } from './testing/schemas';

ModuleRegistry.registerModules([AllCommunityModule]);

/** The columns `ToolCallRow` declares groupable. */
const SCHEMA = E03_SCHEMA.map((c) => ({
  ...c,
  groupable: ['sessionId', 'tool', 'status'].includes(c.name!),
}));
const QUERY = '/api/v1/extracts/E03/query';

@Component({
  imports: [GroupedGrid],
  template: `<app-grouped-grid
    gridId="e03"
    endpoint="/extracts/E03/query"
    schemaUrl="/extracts/E03/schema"
    [columnsShown]="['tool', 'status']"
  />`,
})
class Host {}

let http: HttpTestingController;
let harness: RouterTestingHarness;

const element = () => harness.routeNativeElement as HTMLElement;

async function settle(): Promise<void> {
  for (let i = 0; i < 3; i++) {
    harness.detectChanges();
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
}

/** The one pending request to `url`. */
async function take(url: string): Promise<TestRequest> {
  let found: TestRequest[] = [];
  await vi.waitFor(
    () => {
      harness.detectChanges();
      found = http.match((r) => r.url === url);
      expect(found.length).toBe(1);
    },
    { timeout: 4000 },
  );
  return found[0];
}

async function open(url: string): Promise<void> {
  harness = await RouterTestingHarness.create(url);
  (await take('/api/v1/settings')).flush({ redaction: { enabled: true } });
  (await take('/api/v1/extracts/E03/schema')).flush(SCHEMA);
}

const cell = (col: string) => element().querySelector<HTMLElement>(`.ag-cell[col-id="${col}"]`);

async function shows(col: string, text: string): Promise<void> {
  await vi.waitFor(() => {
    harness.detectChanges();
    expect(cell(col)?.textContent).toContain(text);
  });
}

function click(selector: string): void {
  element().querySelector<HTMLElement>(selector)!.click();
}

const params = () => new URLSearchParams(TestBed.inject(Location).path().split('?')[1] ?? '');
const crumbs = () =>
  [...element().querySelectorAll('.breadcrumb-item')].map((e) => e.textContent!.trim());

describe('GroupedGrid', () => {
  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([{ path: 'x', component: Host }]),
        { provide: BASE_PATH, useValue: '' },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  it('groups by tool, drills into a group and returns by the breadcrumb', async () => {
    await open('/x?other=1');
    (await take(QUERY)).flush({ rows: [], lastRow: 0 });
    await settle();

    click('.add');
    await settle();
    expect(
      [...element().querySelectorAll('[data-column]')].map((e) => e.getAttribute('data-column')),
    ).toEqual(['sessionId', 'tool', 'status']);
    click('[data-column="tool"]');

    const grouped = await take(QUERY);
    expect(grouped.request.body.groupBy).toEqual(['tool']);
    grouped.flush({ rows: [{ tool: 'Read', count: 7 }], lastRow: 1 });
    await shows('count', '7');
    await shows('tool', 'Read');
    expect(params().get('groupBy')).toBe('tool');

    cell('count')!.click();
    const rows = await take(QUERY);
    expect(rows.request.body.groupBy).toBeUndefined();
    expect(rows.request.body.filterModel).toEqual({
      tool: { filterType: 'multi', values: ['Read'] },
    });
    rows.flush({ rows: [{ toolUseId: 't1', tool: 'Read', status: 'OK' }], lastRow: 1 });
    await shows('status', 'ok');
    expect(params().get('drill')).toBe('["Read"]');
    expect(params().get('other')).toBe('1');
    expect(crumbs()).toEqual(['All', 'Tool: Read']);

    click('.breadcrumb-item a');
    const back = await take(QUERY);
    expect(back.request.body.groupBy).toEqual(['tool']);
    expect(back.request.body.filterModel).toEqual({});
    back.flush({ rows: [{ tool: 'Read', count: 7 }], lastRow: 1 });
    await shows('count', '7');
    expect(params().get('drill')).toBeNull();
    expect(crumbs()).toEqual([]);
  });

  it('opens the levels of an address, and keeps outer keys when a level is removed', async () => {
    await open('/x?groupBy=tool,status&drill=%5B%22Bash%22%5D');
    const second = await take(QUERY);
    expect(second.request.body.groupBy).toEqual(['status']);
    expect(second.request.body.filterModel.tool.values).toEqual(['Bash']);
    second.flush({ rows: [{ status: null, count: 2 }], lastRow: 1 });
    await shows('count', '2');

    cell('count')!.click();
    const leaf = await take(QUERY);
    expect(leaf.request.body.groupBy).toBeUndefined();
    expect(leaf.request.body.filterModel.status.values).toEqual([null]);
    leaf.flush({ rows: [], lastRow: 0 });
    await settle();
    expect(crumbs()).toEqual(['All', 'Tool: Bash', 'Status: (empty)']);

    click('[data-chip="status"] .remove');
    const plain = await take(QUERY);
    expect(plain.request.body.groupBy).toBeUndefined();
    expect(Object.keys(plain.request.body.filterModel)).toEqual(['tool']);
    plain.flush({ rows: [], lastRow: 0 });
    await settle();
    expect(crumbs()).toEqual(['All', 'Tool: Bash']);
  });

  const view = (name: string, isDefault: boolean, state: object) => ({
    id: 1,
    gridId: 'e03',
    name,
    isDefault,
    state,
  });

  it('takes the grouping and sort of the default view', async () => {
    await open('/x');
    (await take('/api/v1/views')).flush([
      view('by tool', true, {
        columnState: [{ colId: 'count', sort: 'desc', sortIndex: 0 }],
        filterModel: {},
        groupBy: ['tool'],
      }),
    ]);
    await vi.waitFor(() => {
      harness.detectChanges();
      expect(params().get('groupBy')).toBe('tool');
    });
    await settle();
    const last = http.match((r) => r.url === QUERY).at(-1)!;
    expect(last.request.body.groupBy).toEqual(['tool']);
    expect(last.request.body.sortModel).toEqual([{ colId: 'count', sort: 'desc' }]);
  });

  it('removes the grouping for a plain view, and restores its filters', async () => {
    await open('/x?groupBy=tool');
    (await take('/api/v1/views')).flush([
      view('reads', false, {
        columnState: [{ colId: 'tool', sort: 'asc', sortIndex: 0 }],
        filterModel: { status: { filterType: 'multi', values: ['OK'] } },
        groupBy: [],
      }),
    ]);
    (await take(QUERY)).flush({ rows: [], lastRow: 0 });
    await settle();

    click('.views');
    await settle();
    click('.view');
    await vi.waitFor(() => {
      harness.detectChanges();
      expect(params().get('groupBy')).toBeNull();
    });
    await settle();
    const last = http.match((r) => r.url === QUERY).at(-1)!;
    expect(last.request.body.groupBy).toBeUndefined();
    expect(last.request.body.sortModel).toEqual([{ colId: 'tool', sort: 'asc' }]);
    expect(last.request.body.filterModel.status.values).toEqual(['OK']);
  });

  it('ignores columns of the address that cannot be grouped', async () => {
    await open('/x?groupBy=latencyMs,tool&drill=%5B5%5D');
    const request = await take(QUERY);
    expect(request.request.body.groupBy).toEqual(['tool']);
    expect(request.request.body.filterModel).toEqual({});
  });
});

describe('group state', () => {
  it('reads a damaged drill as the top level', () => {
    for (const drill of ['nope', '{"a":1}', '[{}]']) {
      expect(parseGroupState('tool', drill)).toEqual({ groupBy: ['tool'], drill: [] });
    }
  });

  it('keeps the keys of unchanged outer levels only', () => {
    const state = parseGroupState('tool,status,tool', '["Read","OK","x"]');
    expect(state).toEqual({ groupBy: ['tool', 'status'], drill: ['Read', 'OK'] });
    expect(keepDrill(state, ['tool', 'sessionId']).drill).toEqual(['Read']);
    expect(keepDrill(state, ['status', 'tool']).drill).toEqual([]);
    expect(drillFilters(state)['status']).toEqual({ filterType: 'multi', values: ['OK'] });
  });
});
