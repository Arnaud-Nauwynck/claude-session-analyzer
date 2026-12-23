import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { BASE_PATH } from '../api/variables';
import { RawEntryPanel } from './raw-entry-panel';

const URL = '/api/v1/sessions/s1/entries/u1';
const MASKED = '{"key":"<REDACTED:token>"}';

let http: HttpTestingController;
let fixture: ComponentFixture<RawEntryPanel>;

const element = () => fixture.nativeElement as HTMLElement;
const reveal = () => element().querySelector<HTMLButtonElement>('button.reveal');

async function take(url = URL): Promise<TestRequest> {
  let found: TestRequest[] = [];
  await vi.waitFor(() => {
    fixture.detectChanges();
    found = http.match((r) => r.url === url);
    expect(found.length).toBe(1);
  });
  return found[0];
}

async function shows(text: string): Promise<void> {
  await vi.waitFor(() => {
    fixture.detectChanges();
    expect(element().textContent).toContain(text);
  });
}

describe('RawEntryPanel', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: BASE_PATH, useValue: '' },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(RawEntryPanel);
    fixture.componentRef.setInput('entry', { sessionId: 's1', entryUuid: 'u1' });
  });

  it('reveals the secrets on request, and masks the next entry again', async () => {
    const first = await take();
    expect(first.request.params.has('reveal')).toBe(false);
    first.flush(MASKED, { headers: { 'X-Ccsa-Reveal': 'available' } });
    await shows('Secrets are masked');

    reveal()!.click();
    const second = await take();
    expect(second.request.params.get('reveal')).toBe('true');
    second.flush('{"key":"hunter2"}', { headers: { 'X-Ccsa-Reveal': 'available' } });
    await shows('Secrets are shown unmasked');

    fixture.componentRef.setInput('entry', { sessionId: 's1', entryUuid: 'u2' });
    const next = await take('/api/v1/sessions/s1/entries/u2');
    expect(next.request.params.has('reveal')).toBe(false);
  });

  it('offers no reveal when the server does not allow it', async () => {
    (await take()).flush(MASKED);
    await shows('only on the machine running ccsa');
    expect(reveal()).toBeNull();
  });
});
