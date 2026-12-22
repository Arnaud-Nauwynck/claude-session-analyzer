import { Location } from '@angular/common';
import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { AllCommunityModule, ModuleRegistry, getGridApi } from 'ag-grid-community';
import { BASE_PATH } from '../api/variables';
import { routes } from '../app.routes';
import type { ColumnDef } from '../grid/grid-model';
import { E01_SCHEMA } from '../grid/testing/schemas';
import { SESSION_COLUMNS } from './sessions';

ModuleRegistry.registerModules([AllCommunityModule]);

const QUERY = '/api/v1/sessions/query';

/** E01 as the server serves it: three multi filters and the two derived counts. */
const SCHEMA: ColumnDef[] = [
  ...E01_SCHEMA.map((c) =>
    ['project', 'gitBranch', 'models'].includes(c.name!)
      ? { ...c, filterType: 'MULTI' as const }
      : c,
  ),
  ...['filesChanged', 'errors'].map((name) => ({
    name,
    kind: 'LONG' as const,
    filterType: 'NUMBER' as const,
    sortable: true,
  })),
];

let http: HttpTestingController;
let harness: RouterTestingHarness;

const element = () => harness.routeNativeElement as HTMLElement;

async function take(url: string): Promise<TestRequest> {
  let found: TestRequest[] = [];
  // Generous: the first test also loads the lazy route and starts the grid.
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

async function open(url: string): Promise<TestRequest> {
  harness = await RouterTestingHarness.create(url);
  (await take('/api/v1/settings')).flush({ redaction: { enabled: true } });
  (await take('/api/v1/extracts/E01/schema')).flush(SCHEMA);
  return take(QUERY);
}

const grid = () => getGridApi(element().querySelector('ag-grid-angular')!)!;

describe('SessionsPage', () => {
  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes, withComponentInputBinding()),
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: BASE_PATH, useValue: '' },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  it('shows the session columns and opens a session on a row click', async () => {
    const request = await open('/sessions');
    expect(request.request.body.filterModel).toEqual({});
    request.flush({ rows: [{ sessionId: 's1', title: 'Fix it', errors: 2 }], lastRow: 1 });

    expect(element().querySelector('[data-testid="grid-sessions"]')).not.toBeNull();
    const shown = grid()
      .getColumnState()
      .filter((c) => !c.hide)
      .map((c) => c.colId);
    expect(shown).toEqual(SESSION_COLUMNS);
    for (const id of ['project', 'gitBranch', 'start', 'models']) {
      expect(grid().getColumnDef(id)?.filter).toBeTruthy();
    }

    const title = () => element().querySelector<HTMLElement>('.ag-cell[col-id="title"]');
    await vi.waitFor(() => expect(title()?.textContent).toContain('Fix it'));
    title()!.click();
    await vi.waitFor(() => expect(TestBed.inject(Location).path()).toBe('/sessions/s1'));
  });

  it('restricts the grid to the project of the address', async () => {
    const request = await open('/sessions?project=-a');
    expect(request.request.body.filterModel).toEqual({
      project: { filterType: 'multi', values: ['-a'] },
    });
    request.flush({ rows: [], lastRow: 0 });
    expect(element().querySelector('[data-testid="project-filter"]')?.textContent).toContain('-a');
    expect(element().querySelector('[data-testid="files-link"]')?.getAttribute('href')).toBe(
      '/projects/-a/files',
    );
  });
});
