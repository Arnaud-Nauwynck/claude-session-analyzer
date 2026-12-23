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
import { GRID_STATE_PREFIX } from '../grid/column-state';

ModuleRegistry.registerModules([AllCommunityModule]);

const PROJECTS = '/api/v1/projects';
const STATS = '/api/v1/stats/patterns/query';

const project = (encodedDir: string, displayName: string, sessionCount: number) => ({
  encodedDir,
  displayName,
  sessionCount,
  lastActivity: '2026-12-20T10:00:00Z',
  inputTokens: 1234,
});

let http: HttpTestingController;
let harness: RouterTestingHarness;

const element = () => harness.routeNativeElement as HTMLElement;

async function settle(): Promise<void> {
  for (let i = 0; i < 3; i++) {
    harness.detectChanges();
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
}

async function take(url: string): Promise<TestRequest> {
  let found: TestRequest[] = [];
  await vi.waitFor(() => {
    harness.detectChanges();
    found = http.match((r) => r.url === url);
    expect(found.length).toBe(1);
  });
  return found[0];
}

async function open(): Promise<void> {
  harness = await RouterTestingHarness.create('/projects');
  (await take(PROJECTS)).flush([project('-a', 'alpha', 3), project('-b', 'beta', 1)]);
  const stats = await take(STATS);
  expect(stats.request.params.getAll('groupBy')).toEqual(['project', 'pattern']);
  stats.flush({
    rows: ['grep', 'mvn', 'git', 'ls'].map((pattern, i) => ({
      project: '-a',
      pattern,
      calls: 40 - i,
    })),
    lastRow: 4,
  });
  await settle();
}

const rowOf = (id: number) => element().querySelectorAll<HTMLElement>(`.ag-row[row-index="${id}"]`);
const cell = (row: number, col: string) =>
  [...rowOf(row)]
    .map((r) => r.querySelector<HTMLElement>(`[col-id="${col}"]`))
    .find((c) => c !== null)!;
const grid = () => getGridApi(element().querySelector('ag-grid-angular')!)!;

describe('ProjectsPage', () => {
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

  it('lists projects with tokens, the top three patterns and links', async () => {
    await open();
    expect(element().querySelector('[data-testid="grid-projects"]')).not.toBeNull();
    await vi.waitFor(() => expect(cell(0, 'name').textContent).toContain('alpha'));
    expect(cell(0, 'inputTokens').textContent).toContain('1,234');
    expect(cell(0, 'topPatterns').textContent?.trim()).toBe('grep (40), mvn (39), git (38)');
    await vi.waitFor(() =>
      expect(cell(0, 'actions').querySelector('.files-link')?.getAttribute('href')).toBe(
        '/projects/-a/files',
      ),
    );
    expect(cell(0, 'actions').querySelector('.sessions-link')?.getAttribute('href')).toBe(
      '/sessions?project=-a',
    );
  });

  it('opens the sessions of the clicked project', async () => {
    await open();
    await vi.waitFor(() => expect(cell(1, 'name').textContent).toContain('beta'));
    cell(1, 'name').click();
    await vi.waitFor(() => expect(TestBed.inject(Location).path()).toBe('/sessions?project=-b'));
  });

  it('shows the memory of a project, or says there is none', async () => {
    await open();
    await vi.waitFor(() => expect(cell(0, 'actions').querySelector('.memory')).not.toBeNull());
    cell(0, 'actions').querySelector<HTMLButtonElement>('.memory')!.click();
    (await take(`${PROJECTS}/-a/memory`)).flush('', { status: 404, statusText: 'Not Found' });
    await settle();
    expect(element().querySelector('[data-testid="project-memory"]')?.textContent).toContain(
      'No memory is available',
    );
    expect(TestBed.inject(Location).path()).toBe('/projects');
  });

  it('shows the memory index, then a chosen topic file', async () => {
    await open();
    await vi.waitFor(() => expect(cell(0, 'actions').querySelector('.memory')).not.toBeNull());
    cell(0, 'actions').querySelector<HTMLButtonElement>('.memory')!.click();
    (await take(`${PROJECTS}/-a/memory`)).flush({
      files: [
        { name: 'MEMORY.md', content: 'the index' },
        { name: 'about.md', content: 'the topic' },
      ],
    });
    const card = () => element().querySelector('[data-testid="project-memory"]')!;
    await vi.waitFor(() => {
      harness.detectChanges();
      expect(card().querySelector('app-message-viewer')?.textContent).toContain('the index');
    });

    [...card().querySelectorAll<HTMLButtonElement>('.nav-pills button')]
      .find((b) => b.textContent?.trim() === 'about.md')!
      .click();
    await vi.waitFor(() => {
      harness.detectChanges();
      expect(card().querySelector('app-message-viewer')?.textContent).toContain('the topic');
    });
  });

  it('stores the filters and restores them', async () => {
    await open();
    grid().setFilterModel({ name: { filterType: 'text', type: 'contains', filter: 'bet' } });
    await settle();
    const stored = JSON.parse(localStorage.getItem(GRID_STATE_PREFIX + 'projects')!);
    expect(stored.filters.name.filter).toBe('bet');

    await harness.navigateByUrl('/nope');
    harness.detectChanges();
    await harness.navigateByUrl('/projects');
    (await take(PROJECTS)).flush([project('-a', 'alpha', 3), project('-b', 'beta', 1)]);
    (await take(STATS)).flush({ rows: [], lastRow: 0 });
    await settle();
    expect(grid().getFilterModel()['name'].filter).toBe('bet');
    expect(grid().getDisplayedRowCount()).toBe(1);
  });
});
