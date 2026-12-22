import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { AllCommunityModule, GridApi, ModuleRegistry, getGridApi } from 'ag-grid-community';
import { BASE_PATH } from '../api/variables';
import { GRID_STATE_PREFIX } from './column-state';
import { ExtractGrid } from './extract-grid';
import { E03_SCHEMA } from './testing/schemas';

ModuleRegistry.registerModules([AllCommunityModule]);

const QUERY = '/api/v1/extracts/E03/query';
const STATUS_VALUES = '/api/v1/extracts/E03/values/status';

let http: HttpTestingController;
let fixture: ComponentFixture<ExtractGrid>;

const root = () => fixture.nativeElement as HTMLElement;
const grid = (): GridApi => getGridApi(root().querySelector('ag-grid-angular')!)!;
const popup = () => document.querySelector<HTMLElement>('app-multi-select-filter')!;
const checkbox = (value: string) =>
  popup().querySelector<HTMLInputElement>(`input[type="checkbox"][value="${value}"]`)!;
const button = (selector: string) => popup().querySelector<HTMLButtonElement>(selector)!;

async function settle(): Promise<void> {
  for (let i = 0; i < 3; i++) {
    fixture.detectChanges();
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
}

async function take(url: string): Promise<TestRequest> {
  let found: TestRequest[] = [];
  await vi.waitFor(() => {
    fixture.detectChanges();
    found = http.match((r) => r.url === url);
    expect(found.length).toBe(1);
  });
  return found[0];
}

async function create(inputs: Record<string, unknown> = {}): Promise<void> {
  fixture = TestBed.createComponent(ExtractGrid);
  const all = {
    gridId: 'e03',
    endpoint: '/extracts/E03/query',
    schemaUrl: '/extracts/E03/schema',
    ...inputs,
  };
  for (const [name, value] of Object.entries(all)) {
    fixture.componentRef.setInput(name, value);
  }
  (await take('/api/v1/settings')).flush({ redaction: { enabled: true } });
  (await take('/api/v1/extracts/E03/schema')).flush(E03_SCHEMA);
  await settle();
}

/** Opens the filter popup of a column and answers its request for the values. */
async function open(column: string, values: string[]): Promise<void> {
  grid().showColumnFilter(column);
  (await take(`/api/v1/extracts/E03/values/${column}`)).flush(values);
  await settle();
}

/** Answers the next page request and returns its filter model. */
async function answerQuery(): Promise<Record<string, unknown>> {
  const request = await take(QUERY);
  request.flush({ rows: [], lastRow: 0 });
  await settle();
  return request.request.body.filterModel;
}

describe('MultiSelectFilter', () => {
  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: BASE_PATH, useValue: '' },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    // AG Grid closes a popup whose anchor has no size, and jsdom gives no element one.
    vi.spyOn(Element.prototype, 'getBoundingClientRect').mockReturnValue(new DOMRect(1, 1, 10, 10));
  });

  afterEach(() => {
    fixture.destroy();
    vi.restoreAllMocks();
  });

  it('turns checked values into the model and refreshes the datasource', async () => {
    await create();
    await answerQuery();
    await open('status', ['OK', 'ERROR', 'ORPHAN']);
    expect(document.activeElement).toBe(popup().querySelector('input[type="search"]'));

    checkbox('ERROR').click();
    const model = { filterType: 'multi', values: ['ERROR'] };
    expect(await answerQuery()).toEqual({ status: model });
    expect(grid().getFilterModel()).toEqual({ status: model });
    expect(grid().isAnyFilterPresent()).toBe(true);
    expect(popup().querySelector('.chips')?.textContent).toContain('ERROR');
    const stored = JSON.parse(localStorage.getItem(GRID_STATE_PREFIX + 'e03')!);
    expect(stored.filters).toEqual({ status: model });

    button('.all').click();
    expect(await answerQuery()).toEqual({
      status: { filterType: 'multi', values: ['ERROR', 'OK', 'ORPHAN'] },
    });
    button('[aria-label="Remove OK"]').click();
    expect(await answerQuery()).toEqual({
      status: { filterType: 'multi', values: ['ERROR', 'ORPHAN'] },
    });
    button('.none').click();
    expect(await answerQuery()).toEqual({});
    expect(grid().isAnyFilterPresent()).toBe(false);
  });

  it('searches the server once the typing pauses, keeping the selection', async () => {
    await create();
    await answerQuery();
    await open('status', ['OK', 'ERROR']);
    checkbox('OK').click();
    await answerQuery();

    const search = popup().querySelector<HTMLInputElement>('input[type="search"]')!;
    for (const text of ['e', 'er']) {
      search.value = text;
      search.dispatchEvent(new Event('input'));
    }
    expect(http.match((r) => r.url === STATUS_VALUES)).toEqual([]);
    const request = await take(STATUS_VALUES);
    expect(request.request.params.get('q')).toBe('er');
    request.flush(['ERROR']);
    await settle();
    expect(checkbox('OK')).toBeNull();
    expect(popup().querySelector('.chips')?.textContent).toContain('OK');

    button('.all').click();
    expect(await answerQuery()).toEqual({
      status: { filterType: 'multi', values: ['OK', 'ERROR'] },
    });
  });

  it('restores a stored selection into the first request, and reset clears it', async () => {
    const model = { filterType: 'multi', values: ['ERROR'] };
    localStorage.setItem(
      GRID_STATE_PREFIX + 'e03',
      JSON.stringify({ columns: [], filters: { status: model } }),
    );
    await create();
    expect(await answerQuery()).toEqual({ status: model });
    await open('status', ['OK', 'ERROR']);
    expect(checkbox('ERROR').checked).toBe(true);
    expect(checkbox('OK').checked).toBe(false);

    root().querySelector<HTMLButtonElement>('.reset')!.click();
    expect(await answerQuery()).toEqual({});
    expect(grid().getFilterModel()).toEqual({});
  });

  it('sends booleans in the lower case the server reads', async () => {
    await create();
    await answerQuery();
    await open('isError', ['FALSE', 'TRUE']);
    checkbox('true').click();
    expect(await answerQuery()).toEqual({ isError: { filterType: 'multi', values: ['true'] } });
  });

  it('filters the rows itself in the client-side row model', async () => {
    await create({ rowModel: 'clientSide', endpoint: '/sessions/s1/extracts/E03' });
    (await take('/api/v1/sessions/s1/extracts/E03')).flush({
      rows: [
        { toolUseId: 't1', status: 'OK', isError: false },
        { toolUseId: 't2', status: 'ERROR', isError: true },
        { toolUseId: 't3', status: 'ERROR', isError: true },
      ],
      truncated: false,
    });
    await settle();
    await open('isError', ['FALSE', 'TRUE']);
    checkbox('true').click();
    await settle();
    expect(grid().getDisplayedRowCount()).toBe(2);
  });

  it('says when the values cannot be loaded', async () => {
    await create();
    await answerQuery();
    grid().showColumnFilter('status');
    (await take(STATUS_VALUES)).flush('', { status: 500, statusText: 'Server Error' });
    await settle();
    expect(popup().querySelector('[role="alert"]')?.textContent).toContain('could not be loaded');
  });
});
