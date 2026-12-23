import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { AllCommunityModule, ModuleRegistry, getGridApi } from 'ag-grid-community';
import { Observable, Subject } from 'rxjs';
import type { Job } from '../../api/model/job';
import { BASE_PATH } from '../../api/variables';
import { JobWatcher } from '../patterns/job-watcher';
import { IndexStatusPage } from './index-status';

ModuleRegistry.registerModules([AllCommunityModule]);

let http: HttpTestingController;
let fixture: ComponentFixture<IndexStatusPage>;
let events: Subject<Job>;
let watched: number[];

const element = () => fixture.nativeElement as HTMLElement;
const button = () => element().querySelector('button.reindex') as HTMLButtonElement;

async function take(url: string): Promise<TestRequest> {
  let found: TestRequest[] = [];
  await vi.waitFor(
    () => {
      fixture.detectChanges();
      found = http.match((r) => r.url === url);
      expect(found.length).toBe(1);
    },
    { timeout: 4000 },
  );
  return found[0];
}

const run = (id: number, driftCount: number) => ({
  id,
  started: '2026-12-20T10:00:00Z',
  finished: '2026-12-20T10:00:01Z',
  files: 3,
  entries: 40,
  skippedLines: 2,
  driftCount,
  durationMs: 1000,
});

describe('IndexStatusPage', () => {
  beforeEach(() => {
    events = new Subject<Job>();
    watched = [];
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: BASE_PATH, useValue: '' },
        {
          provide: JobWatcher,
          useValue: {
            watch: (id: number): Observable<Job> => {
              watched.push(id);
              return events;
            },
          },
        },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(IndexStatusPage);
  });

  it('lists the runs and shows the drift of the newest run that has some', async () => {
    (await take('/api/v1/jobs')).flush([]);
    (await take('/api/v1/index/runs')).flush([run(2, 0), run(1, 1)]);
    (await take('/api/v1/index/runs/1/drift')).flush({
      runId: 1,
      findings: [
        {
          version: '9.9.9',
          kind: 'unknown-field',
          name: 'user.brandNewField',
          count: 4,
          file: 'projects/p/s.jsonl',
          line: 7,
          example: 'number',
          acknowledged: false,
        },
      ],
    });
    await vi.waitFor(() => {
      fixture.detectChanges();
      expect(element().textContent).toContain('Claude Code 9.9.9');
      expect(element().textContent).toContain('user.brandNewField');
      const grid = getGridApi(element().querySelector('ag-grid-angular')!)!;
      expect(grid.getDisplayedRowCount()).toBe(2);
    });
  });

  it('starts a re-index, shows its progress and reloads the runs when it ends', async () => {
    (await take('/api/v1/jobs')).flush([]);
    (await take('/api/v1/index/runs')).flush([]);

    button().click();
    const post = await take('/api/v1/index/run');
    expect(post.request.method).toBe('POST');
    post.flush({ id: 5, kind: 'reindex', state: 'QUEUED', progress: 0, total: 0 });
    expect(watched).toEqual([5]);

    events.next({ id: 5, kind: 'reindex', state: 'RUNNING', progress: 1, total: 4 });
    fixture.detectChanges();
    expect(element().querySelector('[data-testid="job"]')?.textContent).toContain('1 of 4');
    expect(element().querySelector('[role="progressbar"]')?.getAttribute('aria-valuenow')).toBe(
      '1',
    );
    expect(button().disabled).toBe(true);

    events.next({ id: 5, kind: 'reindex', state: 'SUCCEEDED', progress: 4, total: 4 });
    events.complete();
    (await take('/api/v1/index/runs')).flush([run(3, 0)]);
    (await take('/api/v1/index/runs/3/drift')).flush({ runId: 3, findings: [] });
    await vi.waitFor(() => {
      fixture.detectChanges();
      expect(element().textContent).toContain('No unknown types or fields.');
    });
    expect(button().disabled).toBe(false);
  });

  it('shows the redaction matches per rule', async () => {
    (await take('/api/v1/jobs')).flush([]);
    (await take('/api/v1/index/runs')).flush([]);
    (await take('/api/v1/index/status')).flush({
      sessionCount: 3,
      redaction: { enabled: true, totalMatches: 7, matchesPerRule: { bearer: 7, 'aws-key': 0 } },
    });
    await vi.waitFor(() => {
      fixture.detectChanges();
      const rows = element().querySelectorAll('[data-testid="redaction"] tbody tr');
      expect([...rows].map((r) => r.textContent?.replace(/\s+/g, ''))).toEqual([
        'bearer7',
        'aws-key0',
      ]);
    });
    expect(element().textContent).toContain('7 matches masked');
  });

  it('watches the jobs that are already running', async () => {
    (await take('/api/v1/jobs')).flush([{ id: 9, kind: 'rematch', state: 'RUNNING' }]);
    (await take('/api/v1/index/runs')).flush([]);
    expect(watched).toEqual([9]);
    fixture.detectChanges();
    expect(element().querySelector('[data-testid="job"]')?.textContent).toContain('rematch job 9');
    expect(button().disabled).toBe(false);
  });
});
