import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { Subject } from 'rxjs';
import type { Job } from '../../api/model/job';
import { BASE_PATH } from '../../api/variables';
import { routes } from '../../app.routes';
import '../../grid/register-modules';
import { JobWatcher } from './job-watcher';
import { draftForCommand, inputOf, patternRows, withTool, NEW_DRAFT } from './pattern-model';

const API = '/api/v1';

const pattern = (id: number, name: string, group?: string) => ({
  id,
  name,
  group,
  tool: 'Bash',
  syntax: 'RULE',
  expression: `Bash(${name}*)`,
  resultFilter: 'ANY',
  priority: 0,
  enabled: true,
  version: 1,
  builtin: id === 1,
});

const preview = (matches: number) => ({
  scanned: 100,
  toolCalls: 80,
  matches,
  share: matches / 80,
  samples: [{ toolUseId: 't1', tool: 'Bash', input: '{"command":"mvn test"}', status: 'OK' }],
});

let http: HttpTestingController;
let harness: RouterTestingHarness;
let jobs: Map<number, Subject<Job>>;

const element = () => harness.routeNativeElement as HTMLElement;
const query = <T extends Element = HTMLElement>(selector: string) =>
  element().querySelector<T & HTMLElement>(selector)!;
const text = (selector: string) => query(selector)?.textContent?.replace(/\s+/g, ' ').trim() ?? '';

async function until(check: () => void): Promise<void> {
  await vi.waitFor(
    () => {
      harness.detectChanges();
      check();
    },
    { timeout: 4000 },
  );
}

async function take(method: string, url: string): Promise<TestRequest> {
  let found: TestRequest[] = [];
  await until(() => {
    found = http.match((r) => r.method === method && r.url === url);
    expect(found.length).toBe(1);
  });
  return found[0];
}

function type(selector: string, value: string, event = 'input'): void {
  const field = query<HTMLInputElement>(selector);
  field.value = value;
  field.dispatchEvent(new Event(event));
  harness.detectChanges();
}

/** Answers the requests of a freshly opened page. */
async function open(patterns = [pattern(1, 'git', 'vcs'), pattern(2, 'ls')]): Promise<void> {
  harness = await RouterTestingHarness.create('/patterns');
  (await take('GET', `${API}/patterns`)).flush(patterns);
  (await take('GET', `${API}/tools`)).flush([{ tool: 'Bash', calls: 80 }]);
  (await take('GET', `${API}/patterns/unclassified`)).flush([
    { tool: 'Bash', command: 'npm run', calls: 5, example: 'npm run build' },
  ]);
  (await take('GET', `${API}/patterns/match-mode`)).flush({ mode: 'FIRST' });
  harness.detectChanges();
}

const names = () =>
  [...element().querySelectorAll('[data-testid="grid-patterns"] .ag-cell[col-id="name"] .name')].map(
    (n) => n.textContent,
  );

describe('Tool patterns screen', { timeout: 20_000 }, () => {
  beforeEach(() => {
    localStorage.clear();
    jobs = new Map();
    TestBed.configureTestingModule({
      providers: [
        provideRouter(routes, withComponentInputBinding()),
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: BASE_PATH, useValue: '' },
        {
          provide: JobWatcher,
          useValue: {
            watch: (id: number) => {
              const events = new Subject<Job>();
              jobs.set(id, events);
              return events;
            },
          },
        },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  it('previews a typed expression, saves it, shows the job and lists it', async () => {
    await open();

    type('#pattern-expression', 'Bash(mvn*)');
    let request = await take('POST', `${API}/patterns/preview`);
    expect(request.request.body).toMatchObject({
      syntax: 'RULE',
      expression: 'Bash(mvn*)',
      tool: 'Bash',
    });
    request.flush(preview(12));
    await until(() => expect(text('.preview-matches')).toBe('12'));
    expect(text('[data-testid="preview-summary"]')).toContain('15% of 80 calls');

    type('#pattern-expression', 'Bash(mvn test*)');
    request = await take('POST', `${API}/patterns/preview`);
    request.flush(preview(7));
    await until(() => expect(text('.preview-matches')).toBe('7'));

    expect(query<HTMLButtonElement>('button.save').disabled).toBe(true);
    type('#pattern-name', 'maven tests');
    query<HTMLButtonElement>('button.save').click();
    request = await take('POST', `${API}/patterns`);
    expect(request.request.body).toMatchObject({ name: 'maven tests', enabled: true });
    const saved = { ...pattern(3, 'maven tests'), expression: 'Bash(mvn test*)' };
    request.flush({ pattern: saved, jobId: 9 });

    const all = [pattern(1, 'git', 'vcs'), pattern(2, 'ls'), saved];
    (await take('GET', `${API}/patterns`)).flush(all);
    await until(() => expect(names()).toContain('maven tests'));

    jobs.get(9)!.next({ id: 9, state: 'RUNNING', progress: 40, total: 80 });
    await until(() => expect(text('[data-testid="job"] .job-state')).toBe('50%'));
    await until(() => expect(text('[data-testid="grid-patterns"]')).toContain('re-matching 50%'));

    jobs.get(9)!.next({ id: 9, state: 'SUCCEEDED', progress: 80, total: 80 });
    await until(() => expect(text('[data-testid="job"] .job-state')).toBe('done'));
    (await take('GET', `${API}/patterns`)).flush(all);
    (await take('GET', `${API}/tools`)).flush([]);
    (await take('GET', `${API}/patterns/unclassified`)).flush([]);
  });

  it('shows the groups as a tree and toggles a pattern with a PUT', async () => {
    await open();
    await until(() => expect(names()).toEqual(['ls', 'vcs', 'git']));
    expect(text('[data-testid="grid-patterns"]')).toContain('built-in');

    const box = query<HTMLInputElement>('input[aria-label="Enable ls"]');
    box.click();
    const request = await take('PUT', `${API}/patterns/2`);
    expect(request.request.body).toMatchObject({ name: 'ls', enabled: false, tool: 'Bash' });
    request.flush({ pattern: { ...pattern(2, 'ls'), enabled: false }, jobId: 4 });
    expect(jobs.has(4)).toBe(true);
  });

  it('puts the switch and the match mode back when a change fails', async () => {
    await open();
    await until(() => expect(names()).toEqual(['ls', 'vcs', 'git']));
    const failure = { status: 500, statusText: 'Server Error' };

    const box = query<HTMLInputElement>('input[aria-label="Enable ls"]');
    box.click();
    (await take('PUT', `${API}/patterns/2`)).flush({}, failure);
    (await take('GET', `${API}/patterns`)).flush([pattern(1, 'git', 'vcs'), pattern(2, 'ls')]);
    await until(() =>
      expect(query<HTMLInputElement>('input[aria-label="Enable ls"]').checked).toBe(true),
    );

    query<HTMLInputElement>('#match-mode-ALL').click();
    harness.detectChanges();
    (await take('PUT', `${API}/patterns/match-mode`)).flush({}, failure);
    (await take('GET', `${API}/patterns/match-mode`)).flush({ mode: 'FIRST' });
    await until(() => {
      expect(query<HTMLInputElement>('#match-mode-FIRST').checked).toBe(true);
      expect(query<HTMLInputElement>('#match-mode-ALL').checked).toBe(false);
    });
  });

  it('shows validation errors of the preview', async () => {
    await open();
    type('#pattern-expression', 'Bash(');
    (await take('POST', `${API}/patterns/preview`)).flush(
      { errors: [{ pattern: 'preview', position: 0, message: 'rule must look like Tool(x)' }] },
      { status: 400, statusText: 'Bad Request' },
    );
    await until(() =>
      expect(text('#pattern-expression-errors')).toBe(
        'rule must look like Tool(x) (at position 0)',
      ),
    );
    expect(query('#pattern-expression').classList).toContain('is-invalid');
  });

  it('prefills a new pattern from an unclassified command', async () => {
    await open();
    [...element().querySelectorAll<HTMLButtonElement>('.nav-link')]
      .find((b) => b.textContent?.includes('Unclassified'))!
      .click();
    await until(() => expect(query('[data-testid="unclassified"] tbody tr')).not.toBeNull());
    query('[data-testid="unclassified"] tbody tr').click();
    await until(() =>
      expect(query<HTMLInputElement>('#pattern-expression').value).toBe('Bash(npm run:*)'),
    );
    expect(query<HTMLInputElement>('#pattern-name').value).toBe('npm run');
    (await take('POST', `${API}/patterns/preview`)).flush(preview(5));
  });

  it('changes the match mode', async () => {
    await open();
    await until(() => expect(query<HTMLInputElement>('#match-mode-ALL').disabled).toBe(false));
    query<HTMLInputElement>('#match-mode-ALL').click();
    const request = await take('PUT', `${API}/patterns/match-mode`);
    expect(request.request.body).toEqual({ mode: 'ALL' });
    request.flush({ mode: 'ALL', jobId: 5 });
    (await take('GET', `${API}/patterns/match-mode`)).flush({ mode: 'ALL' });
    await until(() => expect(text('[data-testid="job"]')).toContain('Re-matching every pattern'));
  });
});

describe('pattern model', () => {
  it('nests groups and keeps each below its parent', () => {
    const rows = patternRows(
      [pattern(1, 'a', 'x/y'), pattern(2, 'b', 'x-z'), pattern(3, 'c', 'x')],
      [],
    );
    expect(rows.map((r) => r['path'])).toEqual([
      'g:x',
      'g:x/p3',
      'g:x/g:y',
      'g:x/g:y/p1',
      'g:x-z',
      'g:x-z/p2',
    ]);
  });

  it('keeps a rule and its tool in step', () => {
    const draft = draftForCommand('Bash', 'git log');
    expect(withTool(draft, 'Read').expression).toBe('Read(git log:*)');
    expect(withTool(NEW_DRAFT, 'Grep').expression).toBe('Grep(*)');
    expect(withTool({ ...NEW_DRAFT, syntax: 'GLOB' }, 'Grep').expression).toBe('');
    expect(inputOf({ ...draft, tool: 'Edit' }).tool).toBe('Bash');
  });
});
