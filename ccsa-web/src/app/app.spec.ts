import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { BASE_PATH } from './api/variables';
import { provideRouter, Router, withComponentInputBinding } from '@angular/router';
import { App } from './app';
import { routes } from './app.routes';
import { Screen } from './pages/screen';

describe('App shell', () => {
  beforeEach(async () => {
    localStorage.clear();
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [
        provideRouter(routes, withComponentInputBinding()),
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: BASE_PATH, useValue: '' },
      ],
    }).compileComponents();
  });

  it('renders the main navigation and a theme toggle', async () => {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    const links = Array.from(root.querySelectorAll('nav a')).map((a) => a.textContent?.trim());
    expect(links).toEqual(['Projects', 'Sessions', 'Patterns', 'Pattern stats', 'Search', 'Index']);
    expect(root.querySelector('button.theme-toggle')).not.toBeNull();
  });

  it('redirects the empty path to projects', async () => {
    const fixture = TestBed.createComponent(App);
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/');
    fixture.detectChanges();
    expect(router.url).toBe('/projects');
    expect(fixture.nativeElement.querySelector('h1')?.textContent).toContain('Projects');
  });

  it('passes route parameters to the screen as inputs', async () => {
    const fixture = TestBed.createComponent(App);
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/extracts/E03');
    fixture.detectChanges();
    await fixture.whenStable();
    const screen = fixture.nativeElement.querySelector('app-screen') as HTMLElement;
    expect(screen).not.toBeNull();
    expect(screen.querySelector('dd')?.textContent).toBe('E03');
    expect(Screen).toBeDefined();
  });

  it('shows a not-found screen for unknown addresses', async () => {
    const fixture = TestBed.createComponent(App);
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/nope/nowhere');
    fixture.detectChanges();
    await fixture.whenStable();
    expect(fixture.nativeElement.querySelector('h1')?.textContent).toContain('Not found');
  });
});
