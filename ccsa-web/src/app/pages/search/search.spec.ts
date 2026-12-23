import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { BASE_PATH } from '../../api/variables';
import { routes } from '../../app.routes';

let http: HttpTestingController;
let harness: RouterTestingHarness;

const element = () => harness.routeNativeElement as HTMLElement;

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

async function shows(selector: string, text = ''): Promise<void> {
  await vi.waitFor(
    () => {
      harness.detectChanges();
      expect(element().querySelector(selector)?.textContent).toContain(text);
    },
    { timeout: 4000 },
  );
}

const HIT = {
  kind: 'COMMAND',
  sessionId: 's1',
  agentId: 'a1',
  entryUuid: 'u2',
  toolUseId: 't2',
  project: '-home-x',
  ts: '2026-01-02T03:04:05Z',
  snippet: 'run <mark>maven</mark> &lt;now&gt;',
};

describe('SearchPage', () => {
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

  it('shows highlighted hits and opens the timeline at the clicked one', async () => {
    harness = await RouterTestingHarness.create('/search?q=maven');
    const request = await take('/api/v1/search');
    expect(request.request.params.get('q')).toBe('maven');
    expect(request.request.params.get('startRow')).toBe('0');
    request.flush({ rows: [HIT], lastRow: 1 });
    await shows('.ag-row mark', 'maven');
    await shows('.ag-row app-snippet-cell', 'run maven <now>');

    element().querySelector<HTMLElement>('.ag-row [col-id="snippet"]')!.click();
    await vi.waitFor(() =>
      expect(TestBed.inject(Router).url).toBe('/sessions/s1/timeline?entry=u2&tool=t2&agent=a1'),
    );
  });

  it('puts the words in the address and says when nothing matches', async () => {
    harness = await RouterTestingHarness.create('/search');
    expect(element().querySelector('ag-grid-angular')).toBeNull();

    element().querySelector('input')!.value = ' nothing ';
    element().querySelector('button')!.click();
    const request = await take('/api/v1/search');
    expect(TestBed.inject(Router).url).toBe('/search?q=nothing');
    request.flush({ rows: [], lastRow: 0 });
    await shows('.empty-state', 'Nothing matches');
  });

  it('looks up the same words in the prompt history, in its own tab', async () => {
    harness = await RouterTestingHarness.create('/search?q=maven');
    (await take('/api/v1/search')).flush({ rows: [], lastRow: 0 });

    const tab = () =>
      [...element().querySelectorAll('button')].find((b) => b.textContent === 'Prompt history')!;
    tab().click();
    const request = await take('/api/v1/history/prompts');
    await vi.waitFor(() =>
      expect(TestBed.inject(Router).url).toBe('/search?q=maven&tab=history'),
    );
    expect(request.request.params.get('q')).toBe('maven');
    request.flush([
      { text: 'run maven', sessionId: 's1', project: '/work/a', ts: '2026-01-02T03:04:05Z' },
    ]);
    await shows('tbody tr', 'run maven');
    expect(element().querySelector('tbody a')?.getAttribute('href')).toBe('/sessions/s1');
  });

  it('says when the prompt history cannot be read', async () => {
    harness = await RouterTestingHarness.create('/search?tab=history');
    const request = await take('/api/v1/history/prompts');
    expect(request.request.params.has('q')).toBe(false);
    request.flush('', { status: 500, statusText: 'Server Error' });
    await shows('.alert', '(500)');
  });
});
