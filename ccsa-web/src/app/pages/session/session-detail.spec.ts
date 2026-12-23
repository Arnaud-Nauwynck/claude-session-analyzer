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
import { BASE_PATH } from '../../api/variables';
import { routes } from '../../app.routes';
import { E03_SCHEMA } from '../../grid/testing/schemas';
import { SESSION_TABS } from './session-detail';
import { timelineRow } from './timeline-row';
import { CHART_FACTORY } from './tokens-chart';

const API = '/api/v1';
const DETAIL = {
  sessionId: 's1',
  session: {
    title: 'Fix the build',
    project: '-home-x',
    models: ['opus'],
    inputTokens: 1234,
    parentSessionId: 's0',
  },
  rowCounts: { E01: 1, E02: 1, E03: 1, E06: 0, E07: 0, E09: 0, E18: 0 },
};

let http: HttpTestingController;
let harness: RouterTestingHarness;
const charts: { data?: unknown[] }[] = [];

const element = () => harness.routeNativeElement as HTMLElement;

async function take(url: string): Promise<TestRequest> {
  let found: TestRequest[] = [];
  await vi.waitFor(
    () => {
      harness.detectChanges();
      found = http.match((r) => r.url === API + url);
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

async function open(url: string): Promise<void> {
  harness = await RouterTestingHarness.create(url);
  (await take('/sessions/s1')).flush(DETAIL);
}

const click = (selector: string) => element().querySelector<HTMLElement>(selector)!.click();

describe('SessionDetailPage', () => {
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

  it('shows the header and pages the timeline by cursor', async () => {
    await open('/sessions/s1');
    const first = await take('/sessions/s1/timeline');
    expect(first.request.params.get('conversation')).toBe('true');
    first.flush({
      items: [{ kind: 'prompt', text: 'please fix it', entryUuid: 'abcdef12-1' }],
      nextCursor: 'c1',
    });
    await shows('[data-testid="session-header"]', 'Fix the build');
    await shows('[data-testid="session-header"]', '1,234');
    expect(element().querySelector('a.parent-session')?.getAttribute('href')).toBe('/sessions/s0');
    expect(element().querySelectorAll('[role="tab"]').length).toBe(SESSION_TABS.length);

    const second = await take('/sessions/s1/timeline');
    expect(second.request.params.get('cursor')).toBe('c1');
    second.flush({ items: [{ kind: 'tool_call', tool: 'Bash', input: '{"command":"ls -l"}' }] });
    await shows('[data-testid="timeline"]', 'ls -l');

    click('.timeline-row .toggle');
    await shows('.timeline-row.expanded app-lazy-message-viewer', 'please fix it');

    click('.raw-entry');
    (await take('/sessions/s1/entries/abcdef12-1')).flush('{}');
  });

  it('pages up to the target entry of a subagent and highlights it', async () => {
    await open('/sessions/s1/timeline?entry=u2&tool=t2&agent=a1');
    const first = await take('/sessions/s1/timeline');
    expect(first.request.params.get('agentId')).toBe('a1');
    first.flush({ items: [{ kind: 'prompt', text: 'go', entryUuid: 'u1' }], nextCursor: 'c1' });
    const second = await take('/sessions/s1/timeline');
    expect(second.request.params.get('cursor')).toBe('c1');
    second.flush({
      items: [
        { kind: 'tool_call', tool: 'Bash', input: '{}', entryUuid: 'u2', toolUseId: 't1' },
        { kind: 'tool_call', tool: 'Bash', input: '{}', entryUuid: 'u2', toolUseId: 't2' },
      ],
    });
    await shows('.timeline-row.target.expanded', 'Bash');
    const rows = [...element().querySelectorAll('.timeline-row')];
    expect(rows.findIndex((r) => r.classList.contains('target'))).toBe(2);
    await shows('.agent-filter', 'a1');
  });

  it('says when the target entry is not in the timeline', async () => {
    await open('/sessions/s1/timeline?entry=gone');
    (await take('/sessions/s1/timeline')).flush({
      items: [{ kind: 'prompt', text: 'go', entryUuid: 'u1' }],
    });
    await shows('.target-missing', 'gone');
  });

  it('puts the tab in the address, keeps the page and shows empty states', async () => {
    await open('/sessions/s1/subagents');
    await shows('.empty-state', 'E10');
    const page = element();

    [...element().querySelectorAll<HTMLElement>('[role="tab"]')]
      .find((t) => t.textContent?.includes('Plans'))!
      .click();
    await shows('.empty-state', 'E11');
    expect(TestBed.inject(Location).path()).toBe('/sessions/s1/plans');
    expect(element()).toBe(page);
  });

  for (const [id, extract] of [
    ['files', 'E18'],
    ['commands', 'E06'],
    ['tool-calls', 'E03'],
    ['errors', 'E07'],
    ['tasks', 'E09'],
  ]) {
    it(`loads the ${extract} grid on the ${id} tab`, async () => {
      await open(`/sessions/s1/${id}`);
      (await take('/settings')).flush({ redaction: { enabled: true } });
      (await take(`/extracts/${extract}/schema`)).flush(E03_SCHEMA);
      (await take(`/sessions/s1/extracts/${extract}`)).flush({ rows: [], truncated: false });
      await vi.waitFor(() => {
        harness.detectChanges();
        expect(element().querySelector(`[data-testid="grid-session-${extract}"]`)).not.toBeNull();
      });
    });
  }

  it('shows the subagents as an indented tree', async () => {
    harness = await RouterTestingHarness.create('/sessions/s1/subagents');
    (await take('/sessions/s1')).flush({ ...DETAIL, rowCounts: { E10: 2 } });
    (await take('/settings')).flush({ redaction: { enabled: true } });
    const column = { kind: 'STRING', filterType: 'TEXT', sortable: true, hidden: false };
    (await take('/extracts/E10/schema')).flush(
      ['agentId', 'type', 'description'].map((name) => ({ ...column, name })),
    );
    (await take('/sessions/s1/extracts/E10')).flush({
      rows: [
        { agentId: 'a', type: 'Explore', description: 'look around', depth: 1, path: 'a' },
        { agentId: 'b', type: 'Plan', description: null, depth: 2, path: 'a/b' },
      ],
      truncated: false,
    });
    const names = () => [...element().querySelectorAll('.ag-row .name')].map((n) => n.textContent);
    await vi.waitFor(() => {
      harness.detectChanges();
      expect(names()).toEqual(['look around', 'Plan']);
    });
    // The agent filter would leave no row, so it is not offered.
    expect(element().querySelector('input.subagents')).toBeNull();

    click('.ag-row button[aria-expanded="true"]');
    await vi.waitFor(() => {
      harness.detectChanges();
      expect(names()).toEqual(['look around']);
    });
  });

  it('shows each plan as Markdown, in time order', async () => {
    harness = await RouterTestingHarness.create('/sessions/s1/plans');
    (await take('/sessions/s1')).flush({ ...DETAIL, rowCounts: { E11: 2 } });
    (await take('/settings')).flush({ redaction: { enabled: true } });
    (await take('/extracts/E11/schema')).flush(E03_SCHEMA);
    // One request for the plans, one for the grid.
    const requests: TestRequest[] = [];
    await vi.waitFor(() => {
      harness.detectChanges();
      requests.push(...http.match((r) => r.url === `${API}/sessions/s1/extracts/E11`));
      expect(requests.length).toBe(2);
    });
    for (const request of requests) {
      request.flush({
        rows: [
          { toolUseId: 't2', ts: '2026-01-01T11:00:00Z', planText: null, accepted: false },
          {
            toolUseId: 't1',
            ts: '2026-01-01T10:00:00Z',
            planText: '# First plan',
            accepted: true,
          },
          {
            toolUseId: 't3',
            ts: '2026-01-01T12:00:00Z',
            planText: null,
            planFileContent: '# Archived plan',
            accepted: true,
          },
        ],
        truncated: false,
      });
    }
    await shows('.plan app-message-viewer h1', 'First plan');
    await shows('.plan:nth-of-type(3) app-message-viewer h1', 'Archived plan');
    const plans = element().querySelectorAll('.plan');
    expect(plans.length).toBe(3);
    expect(plans[0].querySelector('.badge')?.textContent).toContain('Accepted');
    expect(plans[1].querySelector('.badge')?.textContent).toContain('Not accepted');
    expect(plans[1].textContent).toContain('no plan text');
  });

  it('charts the turns of the main agent in order', async () => {
    await open('/sessions/s1/tokens');
    (await take('/settings')).flush({ redaction: { enabled: true } });
    (await take('/extracts/E02/schema')).flush(E03_SCHEMA);
    // One request for the chart, one for the grid.
    const requests: TestRequest[] = [];
    await vi.waitFor(() => {
      harness.detectChanges();
      requests.push(...http.match((r) => r.url === `${API}/sessions/s1/extracts/E02`));
      expect(requests.length).toBe(2);
    });
    for (const request of requests) {
      request.flush({
        rows: [
          { index: 1, contextTokens: 20 },
          { index: 0, contextTokens: 10 },
        ],
        truncated: false,
      });
    }
    await vi.waitFor(() => {
      harness.detectChanges();
      expect(charts.at(-1)?.data).toMatchObject([{ contextTokens: 10 }, { contextTokens: 20 }]);
    });
  });

  it('previews, copies and downloads the digest', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    URL.createObjectURL = vi.fn(() => 'blob:x');
    URL.revokeObjectURL = vi.fn();
    const downloaded: string[] = [];
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      downloaded.push(this.download);
    });

    await open('/sessions/s1/digest');
    (await take('/sessions/s1/digest')).flush('# Digest');
    await shows('app-message-viewer', 'Digest');
    click('button.copy');
    await vi.waitFor(() => expect(writeText).toHaveBeenCalledWith('# Digest'));

    click('button.json');
    const json = await take('/sessions/s1/digest');
    expect(json.request.params.get('format')).toBe('json');
    json.flush('{}');
    expect(downloaded).toEqual(['digest-s1.json']);
    vi.restoreAllMocks();
  });

  it('says when there is no such session', async () => {
    harness = await RouterTestingHarness.create('/sessions/nope');
    (await take('/sessions/nope')).flush('', { status: 404, statusText: 'Not Found' });
    await shows('[role="alert"]', 'no session nope');
  });
});

describe('timelineRow', () => {
  it('offers a diff for an Edit call', () => {
    const row = timelineRow(
      {
        kind: 'tool_call',
        tool: 'Edit',
        input: '{"file_path":"/a.ts","old_string":"a","new_string":"b"}',
      },
      0,
    );
    expect(row.edits).toEqual([{ oldString: 'a', newString: 'b' }]);
    expect(row.preview).toBe('/a.ts');
  });
});
