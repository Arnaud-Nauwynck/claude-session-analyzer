import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { BASE_PATH } from '../api/variables';
import { App } from '../app';
import { tokenInterceptor } from './token.interceptor';
import { TOKEN_STORAGE_KEY, TokenService } from './token.service';

describe('API token', () => {
  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        provideHttpClient(withInterceptors([tokenInterceptor])),
        provideHttpClientTesting(),
        { provide: BASE_PATH, useValue: '' },
      ],
    });
  });
  afterEach(() => localStorage.clear());

  const get = (url: string) => {
    TestBed.inject(HttpClient).get(url).subscribe({ error: () => {} });
    return TestBed.inject(HttpTestingController).expectOne(url);
  };

  it('sends the stored token to the API only', () => {
    localStorage.setItem(TOKEN_STORAGE_KEY, 'secret');

    expect(get('/api/v1/projects').request.headers.get('Authorization')).toBe('Bearer secret');
    expect(get('https://example.org/api/v1').request.headers.has('Authorization')).toBe(false);
  });

  it('sends no header without a token', () => {
    expect(get('/api/v1/projects').request.headers.has('Authorization')).toBe(false);
  });

  it('asks for the token once the server refuses, then stores it and reloads', async () => {
    const fixture = TestBed.createComponent(App);
    const root = fixture.nativeElement as HTMLElement;
    const tokens = TestBed.inject(TokenService);
    const reload = vi.spyOn(tokens, 'reload').mockImplementation(() => {});
    await fixture.whenStable();
    expect(root.querySelector('input[type=password]')).toBeNull();

    get('/api/v1/projects').flush(null, { status: 401, statusText: 'Unauthorized' });
    await fixture.whenStable();
    const input = root.querySelector<HTMLInputElement>('input[type=password]')!;
    input.value = ' secret ';
    root.querySelector('form')!.dispatchEvent(new Event('submit'));

    expect(localStorage.getItem(TOKEN_STORAGE_KEY)).toBe('secret');
    expect(reload).toHaveBeenCalled();
  });
});
