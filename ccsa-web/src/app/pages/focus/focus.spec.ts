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
import { BASE_PATH } from '../../api/variables';
import { routes } from '../../app.routes';
import { E03_SCHEMA } from '../../grid/testing/schemas';
import { CHART_FACTORY } from '../session/tokens-chart';

const API = '/api/v1';

const summary = (pathId: number, path: string) => ({
  pathId,
  path,
  isDir: true,
  breadcrumb: [{ id: 1, name: '.' }, ...(pathId === 1 ? [] : [{ id: pathId, name: path }])],
  counters: { scanned: 1200, scannedFiles: 3, read: 5, readFiles: 2, sessions: 1 },
});

const MESSAGE = {
  ts: '2026-01-02T03:04:05Z',
  sessionId: 's1',
  sessionTitle: 'Fix it',
  tool: 'Edit',
  targetPath: 'src/A.java',
  filesHit: 1,
  toolUseId: 'tu1',
  key: 's1 tu1',
};

let http: HttpTestingController;
let harness: RouterTestingHarness;
const charts: { data?: unknown[] }[] = [];

const element = () => harness.routeNativeElement as HTMLElement;
const address = () => TestBed.inject(Location).path();

async function settle(check: () => void): Promise<void> {
  await vi.waitFor(
    () => {
      harness.detectChanges();
      check();
    },
    { timeout: 4000 },
  );
}

async function take(url: string): Promise<TestRequest> {
  let found: TestRequest[] = [];
  await settle(() => {
    found = http.match((r) => r.url === API + url);
    expect(found.length).toBe(1);
  });
  return found[0];
}

async function click(selector: string, text = ''): Promise<void> {
  let target: HTMLElement | undefined;
  await settle(() => {
    target = [...element().querySelectorAll<HTMLElement>(selector)].find((e) =>
      e.textContent?.includes(text),
    );
    expect(target).toBeDefined();
  });
  target!.click();
}

/** Answers the requests of a directory page; returns the message query. */
async function load(id: number, path: string): Promise<TestRequest> {
  (await take(`/files/${id}/summary`)).flush(summary(id, path));
  (await take(`/files/${id}/series`)).flush([{ bucket: '2026-01-02', read: 5 }]);
  (await take(`/files/${id}/sessions`)).flush([{ sessionId: 's1', title: 'Fix it', read: 5 }]);
  (await take('/files/tree')).flush([{ id: 2, name: 'src', path: 'src', isDir: true, read: 4 }]);
  (await take('/files/query')).flush({
    rows: [{ id: 3, path: 'src/A.java', events: 7, read: 4 }],
    lastRow: 1,
  });
  return take(`/files/${id}/messages/query`);
}

// The flows render several grids, which takes longer than the default limit.
describe('FocusPage', { timeout: 30_000 }, () => {
  beforeEach(() => {
    localStorage.clear();
    charts.length = 0;
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes, withComponentInputBinding()),
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: BASE_PATH, useValue: '' },
        {
          provide: CHART_FACTORY,
          useValue: (options: { data?: unknown[] }) => {
            charts.push(options);
            return { destroy: () => undefined };
          },
        },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  it('opens a directory, switches tabs, shows a context and refocuses on a child', async () => {
    harness = await RouterTestingHarness.create('/projects/-p/files/1?branch=main');
    const all = await load(1, '.');
    expect(all.request.params.get('kind')).toBe('all');
    expect(all.request.params.get('scope')).toBe('subtree');
    expect(all.request.params.get('branch')).toBe('main');
    all.flush({ rows: [MESSAGE], lastRow: 1 });
    await settle(() => {
      expect(element().querySelector('[data-testid="tiles"]')?.textContent).toContain('1,200');
      expect(element().querySelector('[data-testid="hot-files"]')?.textContent).toContain('A.java');
      expect(charts.at(-1)?.data).toEqual([{ bucket: '2026-01-02', read: 5 }]);
    });

    await click('[role="tab"]', 'Read');
    const read = await take('/files/1/messages/query');
    expect(read.request.params.get('kind')).toBe('read');
    expect(address()).toBe('/projects/-p/files/1?branch=main&kind=read');
    const hot = await take('/files/query');
    expect(hot.request.body.sortModel).toEqual([{ colId: 'read', sort: 'desc' }]);
    expect(hot.request.body.endRow).toBe(20);
    hot.flush({ rows: [], lastRow: 0 });
    read.flush({ rows: [MESSAGE], lastRow: 1 });

    await click('[data-testid="grid-messages"] .ag-cell[col-id="tool"]', 'Edit');
    const context = await take('/files/1/messages/tu1/context');
    expect(context.request.params.get('sessionId')).toBe('s1');
    context.flush({
      sessionId: 's1',
      entryUuid: 'e1',
      tool: 'Edit',
      prompt: 'please fix it',
      assistantText: 'editing now',
      input: '{"file_path":"/a.ts","old_string":"a","new_string":"b"}',
      resultHead: 'done',
    });
    const history = await take('/files/1/history');
    expect(history.request.params.get('session')).toBe('s1');
    history.flush({
      versions: [
        { version: 1, backupTime: '2026-01-02T03:04:06Z', existed: true, content: 'before edit' },
      ],
      current: 'after edit',
    });
    await settle(() => {
      const diff = element().querySelector('[data-testid="file-history"]');
      expect(diff?.textContent).toContain('From backup v1 to the current file');
      expect(diff?.querySelector('[data-tab="diff"][aria-selected="true"]')).not.toBeNull();
      expect(diff?.querySelector('.mv-editor')?.textContent).toContain('after edit');
    });
    await settle(() => {
      const panel = element().querySelector('app-context-panel');
      expect(panel?.textContent).toContain('please fix it');
      expect(panel?.textContent).toContain('editing now');
      expect(panel?.querySelector('a.timeline-link')?.getAttribute('href')).toBe(
        '/sessions/s1/timeline',
      );
    });
    await click('app-context-panel .raw-entry');
    (await take('/sessions/s1/entries/e1')).flush('{}');

    await click('[data-testid="grid-children"] .ag-cell[col-id="name"]', 'src');
    (await load(2, 'src')).flush({ rows: [], lastRow: 0 });
    expect(address()).toBe('/projects/-p/files/2?branch=main&kind=read');
    await settle(() => {
      expect(element().querySelector('app-context-panel')).toBeNull();
      expect(element().querySelector('[data-testid="breadcrumb"] .active')?.textContent).toContain(
        'src',
      );
    });
  });

  it('limits the queries to the node, and links a session to its files of that path', async () => {
    harness = await RouterTestingHarness.create('/projects/-p/files/2');
    (await load(2, 'src')).flush({ rows: [], lastRow: 0 });

    await click('button.scope-node');
    (await take('/files/2/summary')).flush(summary(2, 'src'));
    for (const url of ['series', 'sessions']) {
      const request = await take(`/files/2/${url}`);
      expect(request.request.params.get('scope')).toBe('node');
      request.flush(url === 'sessions' ? [{ sessionId: 's1', title: 'Fix it' }] : []);
    }
    (await take('/files/2/messages/query')).flush({ rows: [], lastRow: 0 });

    await click('[data-testid="grid-sessions"] .ag-cell[col-id="title"]', 'Fix it');
    await settle(() => expect(address()).toBe('/sessions/s1/files?path=src%2F'));
    (await take('/sessions/s1')).flush({ session: {}, rowCounts: { E18: 2 } });
    (await take('/settings')).flush({ redaction: { enabled: true } });
    (await take('/extracts/E18/schema')).flush(E03_SCHEMA);
    (await take('/sessions/s1/extracts/E18')).flush({
      rows: [{ repoRelPath: 'src/A.java' }, { repoRelPath: 'docs/a.md' }],
      truncated: false,
    });
    await settle(() => {
      expect(element().querySelector('.path-filter')?.textContent).toContain('src/');
      const grid = element().querySelector('[data-testid="grid-session-E18"]');
      expect(getGridApi(grid!)!.getDisplayedRowCount()).toBe(1);
    });
  });

  it('says when there is no such path', async () => {
    harness = await RouterTestingHarness.create('/projects/-p/files/99');
    (await take('/files/99/summary')).flush('', { status: 404, statusText: 'Not Found' });
    await settle(() =>
      expect(element().querySelector('[role="alert"]')?.textContent).toContain('no path 99'),
    );
  });
});
