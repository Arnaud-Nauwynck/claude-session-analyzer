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
import { getGridApi } from 'ag-grid-community';
import { BASE_PATH } from '../api/variables';
import { routes } from '../app.routes';
import '../grid/register-modules';

const TREE = '/api/v1/files/tree';

const row = (id: number, name: string, path: string, isDir: boolean, read = 0) => ({
  id,
  name,
  path,
  isDir,
  scanned: 1,
  read,
  written: 1,
  lastAccess: '2026-01-02T03:04:05Z',
});

const ROOT = row(1, '.', '.', true, 9);
const TOP = [
  row(2, 'docs', 'docs', true, 1),
  row(3, 'src', 'src', true, 5),
  row(4, 'a.md', 'a.md', false, 3),
];
const SRC = [row(5, 'main', 'src/main', true, 4), row(6, 'B.java', 'src/B.java', false, 7)];

let http: HttpTestingController;
let harness: RouterTestingHarness;

const element = () => harness.routeNativeElement as HTMLElement;
const grid = () => getGridApi(element().querySelector('ag-grid-angular')!)!;
const address = () => TestBed.inject(Location).path();

const names = () =>
  Array.from(
    { length: grid().getDisplayedRowCount() },
    (_, i) => grid().getDisplayedRowAtIndex(i)!.data.name as string,
  );

async function shows(expected: string[]): Promise<void> {
  await vi.waitFor(
    () => {
      harness.detectChanges();
      expect(names()).toEqual(expected);
    },
    { timeout: 4000 },
  );
}

/** The next tree request for the children of `parentId` (null: the roots). */
async function take(parentId: number | null): Promise<TestRequest> {
  let found: TestRequest[] = [];
  await vi.waitFor(
    () => {
      harness.detectChanges();
      found = http.match(
        (r) => r.url === TREE && r.params.get('parentId') === (parentId?.toString() ?? null),
      );
      expect(found.length).toBe(1);
    },
    { timeout: 4000 },
  );
  return found[0];
}

async function cell(name: string): Promise<HTMLElement> {
  let found: HTMLElement | undefined;
  await vi.waitFor(() => {
    harness.detectChanges();
    found = [...element().querySelectorAll<HTMLElement>('.ag-cell[col-id="name"]')].find(
      (c) => c.querySelector('.name')?.textContent === name,
    );
    expect(found).toBeDefined();
  });
  return found!;
}

function press(target: HTMLElement, key: string): void {
  target.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true }));
}

async function open(url: string): Promise<void> {
  harness = await RouterTestingHarness.create(url);
  (await take(null)).flush([ROOT]);
  (await take(1)).flush(TOP);
  http.expectOne('/api/v1/projects').flush([{ encodedDir: '-p', displayName: 'P' }]);
  http.expectOne('/api/v1/patterns').flush([{ name: 'grep' }]);
  await shows(['.', 'docs', 'src', 'a.md']);
}

describe('FilesPage', () => {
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

  it('expands src, opens the focus page on Enter and keeps the filters in the URL', async () => {
    await open('/projects/-p/files?branch=main&includeSubagents=false');

    (await cell('src')).querySelector('button')!.click();
    const request = await take(3);
    expect(request.request.params.get('depth')).toBe('1');
    expect(request.request.params.get('branch')).toBe('main');
    expect(request.request.params.get('includeSubagents')).toBe('false');
    request.flush(SRC);
    await shows(['.', 'docs', 'src', 'main', 'B.java', 'a.md']);
    expect(address()).toBe('/projects/-p/files?branch=main&includeSubagents=false');

    press(await cell('B.java'), 'Enter');
    await vi.waitFor(() =>
      expect(address()).toBe('/projects/-p/files/6?branch=main&includeSubagents=false'),
    );
  });

  it('expands and collapses with the arrow keys, loading each directory once', async () => {
    await open('/projects/-p/files');
    press(await cell('src'), 'ArrowRight');
    (await take(3)).flush(SRC);
    await shows(['.', 'docs', 'src', 'main', 'B.java', 'a.md']);

    press(await cell('src'), 'ArrowLeft');
    await shows(['.', 'docs', 'src', 'a.md']);
    press(await cell('src'), 'ArrowRight');
    await shows(['.', 'docs', 'src', 'main', 'B.java', 'a.md']);
    http.expectNone(TREE);

    // ← on a leaf goes to its parent.
    press(await cell('B.java'), 'ArrowLeft');
    expect(grid().getFocusedCell()?.rowIndex).toBe(2);
  });

  it('sorts among siblings, keeping children under their parent', async () => {
    await open('/projects/-p/files');
    (await cell('src')).querySelector('button')!.click();
    (await take(3)).flush(SRC);
    await shows(['.', 'docs', 'src', 'main', 'B.java', 'a.md']);

    grid().applyColumnState({ state: [{ colId: 'read', sort: 'desc' }] });
    await shows(['.', 'src', 'B.java', 'main', 'a.md', 'docs']);
  });

  it('re-queries the expanded directories when a filter changes', async () => {
    await open('/projects/-p/files');
    (await cell('src')).querySelector('button')!.click();
    (await take(3)).flush(SRC);
    await shows(['.', 'docs', 'src', 'main', 'B.java', 'a.md']);

    element().querySelector<HTMLInputElement>('#files-heuristics')!.click();
    const roots = await take(null);
    expect(address()).toBe('/projects/-p/files?source=tool');
    expect(roots.request.params.get('source')).toBe('tool');
    expect(roots.request.params.get('project')).toBe('-p');
    roots.flush([ROOT]);
    (await take(1)).flush(TOP.slice(1));
    const src = await take(3);
    expect(src.request.params.get('source')).toBe('tool');
    src.flush(SRC.slice(1));
    await shows(['.', 'src', 'B.java', 'a.md']);
  });

  it('opens the focus page on a click, and in a new tab on Ctrl-click', async () => {
    await open('/projects/-p/files?from=2026-01-01');
    const opened = vi.spyOn(window, 'open').mockReturnValue(null);
    const counter = () =>
      element().querySelector<HTMLElement>('.ag-row[row-id="4"] .ag-cell[col-id="read"]');
    await vi.waitFor(() => expect(counter()).not.toBeNull());

    counter()!.dispatchEvent(new MouseEvent('click', { bubbles: true, ctrlKey: true }));
    await vi.waitFor(() => expect(opened).toHaveBeenCalled());
    expect(String(opened.mock.calls[0][0])).toContain('/projects/-p/files/4?from=2026-01-01');
    expect(address()).toBe('/projects/-p/files?from=2026-01-01');

    counter()!.click();
    await vi.waitFor(() => expect(address()).toBe('/projects/-p/files/4?from=2026-01-01'));
    opened.mockRestore();
  });
});
