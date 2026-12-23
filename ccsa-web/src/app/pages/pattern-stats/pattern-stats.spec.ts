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
import { AllCommunityModule, ModuleRegistry } from 'ag-grid-community';
import { BASE_PATH } from '../../api/variables';
import { routes } from '../../app.routes';
import { E03_SCHEMA } from '../../grid/testing/schemas';
import { CHART_FACTORY } from '../session/tokens-chart';

ModuleRegistry.registerModules([AllCommunityModule]);

const STATS = '/api/v1/stats/patterns/query';
const CALLS = '/api/v1/extracts/E03/query';

const ROW = {
  calls: 4,
  sessions: 2,
  errorRate: 0.25,
  latencyP50: 120,
  attributedTokensEstimate: 33.4,
  daily: [...Array(29).fill(0), 4],
};

let http: HttpTestingController;
let harness: RouterTestingHarness;
const create = vi.fn(() => ({ destroy: vi.fn() }));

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

async function until(check: () => void): Promise<void> {
  await vi.waitFor(
    () => {
      harness.detectChanges();
      check();
    },
    { timeout: 4000 },
  );
}

const find = (selector: string) => element().querySelector<HTMLElement>(selector);
const cell = (col: string) => find(`.ag-cell[col-id="${col}"]`);
const params = () => new URLSearchParams(TestBed.inject(Location).path().split('?')[1] ?? '');
const crumbs = () =>
  [...element().querySelectorAll('.breadcrumb-item')].map((e) => e.textContent!.trim());

describe('PatternStatsPage', () => {
  beforeEach(() => {
    localStorage.clear();
    create.mockClear();
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes, withComponentInputBinding()),
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: BASE_PATH, useValue: '' },
        { provide: CHART_FACTORY, useValue: create },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  // The whole journey: slow on a busy machine.
  it(
    'groups by pattern and drills into one down to its calls and a raw entry',
    { timeout: 30_000 },
    async () => {
      harness = await RouterTestingHarness.create('/stats/patterns?groupBy=pattern');
      const stats = await take(STATS);
      expect(stats.request.params.get('groupBy')).toBe('pattern');
      expect(stats.request.body.filterModel).toEqual({});
      expect(stats.request.body.sortModel).toEqual([{ colId: 'calls', sort: 'desc' }]);
      stats.flush({ rows: [{ ...ROW, pattern: 'maven-test', patternId: 7 }], lastRow: 1 });

      await until(() => expect(cell('daily')?.querySelector('svg polyline')).toBeTruthy());
      expect(cell('errorRate')!.textContent).toContain('25.0 %');
      expect(element().textContent).toContain('Attributed tokens (estimate)');

      // A click on the row shows the history of the pattern.
      cell('calls')!.click();
      const series = await take('/api/v1/stats/patterns/7/series');
      expect(series.request.params.get('bucket')).toBe('day');
      series.flush([{ bucket: '2026-01-02', calls: 4, errorRate: 0.25 }]);
      await until(() => expect(create).toHaveBeenCalled());

      find('[data-bucket="week"]')!.click();
      const weekly = await take('/api/v1/stats/patterns/7/series');
      expect(weekly.request.params.get('bucket')).toBe('week');
      weekly.flush([]);

      find('button.drill')!.click();
      (await take('/api/v1/settings')).flush({ redaction: { enabled: true } });
      (await take('/api/v1/extracts/E03/schema')).flush(E03_SCHEMA);
      const calls = await take(CALLS);
      expect(calls.request.body.filterModel).toEqual({
        'stats.pattern': { filterType: 'multi', values: ['maven-test'] },
      });
      expect(params().get('drill')).toBe('["maven-test"]');
      expect(crumbs()).toEqual(['All', 'Pattern: maven-test']);
      calls.flush({
        rows: [{ toolUseId: 't1', sessionId: 's1', entryUuid: 'u1', tool: 'Bash', status: 'OK' }],
        lastRow: 1,
      });

      await until(() => expect(cell('tool')?.textContent).toContain('Bash'));
      cell('tool')!.click();
      (await take('/api/v1/sessions/s1/entries/u1')).flush('{}');
      await until(() => expect(find('app-raw-entry-panel')).not.toBeNull());
    },
  );

  it('starts at the groups and opens one level at a time', { timeout: 30_000 }, async () => {
    harness = await RouterTestingHarness.create('/stats/patterns');
    const top = await take(STATS);
    expect(top.request.params.get('groupBy')).toBe('group');
    top.flush({ rows: [{ ...ROW, group: null }], lastRow: 1 });
    await until(() => expect(find('button.drill')?.textContent).toContain('(none)'));

    find('button.drill')!.click();
    const next = await take(STATS);
    expect(next.request.params.get('groupBy')).toBe('pattern');
    expect(next.request.body.filterModel).toEqual({
      group: { filterType: 'multi', values: [null] },
    });
    next.flush({ rows: [], lastRow: 0 });
    expect(crumbs()).toEqual(['All', 'Group: (none)']);
  });
});
