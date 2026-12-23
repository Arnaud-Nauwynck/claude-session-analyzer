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
import { BASE_PATH } from '../api/variables';
import { routes } from '../app.routes';
import type { ColumnDef } from '../grid/grid-model';

ModuleRegistry.registerModules([AllCommunityModule]);

const SCHEMA: ColumnDef[] = [
  { name: 'sessionId', kind: 'STRING', filterType: 'TEXT', sortable: true },
];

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

describe('ExtractsPage', () => {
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

  it('shows the grid of the address and switches it from the dropdown', async () => {
    harness = await RouterTestingHarness.create('/extracts');
    expect(TestBed.inject(Location).path()).toBe('/extracts/E03');
    (await take('/api/v1/extracts')).flush([
      { id: 'E01', title: 'Session summary' },
      { id: 'E03', title: 'Tool calls' },
    ]);
    (await take('/api/v1/settings')).flush({ redaction: { enabled: true } });
    (await take('/api/v1/extracts/E03/schema')).flush(SCHEMA);
    (await take('/api/v1/extracts/E03/query')).flush({ rows: [], lastRow: 0 });

    const select = element().querySelector('select#extract') as HTMLSelectElement;
    expect(select.value).toBe('E03');
    expect(element().querySelector('[data-testid="grid-extract-E03"]')).not.toBeNull();
    expect(element().querySelector('.export-all')).not.toBeNull();

    select.value = 'E01';
    select.dispatchEvent(new Event('change'));
    (await take('/api/v1/settings')).flush({ redaction: { enabled: true } });
    (await take('/api/v1/extracts/E01/schema')).flush(SCHEMA);
    (await take('/api/v1/extracts/E01/query')).flush({ rows: [], lastRow: 0 });

    expect(TestBed.inject(Location).path()).toBe('/extracts/E01');
    expect(element().querySelector('[data-testid="grid-extract-E01"]')).not.toBeNull();
  });
});
