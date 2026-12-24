import { DOCUMENT } from '@angular/common';
import { Injectable, computed, effect, inject, signal } from '@angular/core';
import { PALETTES, ThemeMode } from './palette';

/** localStorage key holding the user's choice: 'light' or 'dark'. */
export const THEME_STORAGE_KEY = 'ccsa.theme';

/**
 * Owns the light/dark theme. The mode is persisted in localStorage, falls back to the operating
 * system preference, and is applied as a `data-theme` attribute plus CSS custom properties on
 * the document root. Grids read the same palette through `ag-theme.ts`.
 */
@Injectable({ providedIn: 'root' })
export class ThemeService {
  private readonly document = inject(DOCUMENT);
  private readonly window = this.document.defaultView;

  readonly mode = signal<ThemeMode>(this.initialMode());
  readonly palette = computed(() => PALETTES[this.mode()]);

  constructor() {
    effect(() => {
      const mode = this.mode();
      this.apply(mode);
      this.store(mode);
    });
  }

  toggle(): void {
    this.mode.update((m) => (m === 'light' ? 'dark' : 'light'));
  }

  private initialMode(): ThemeMode {
    const stored = this.readStored();
    if (stored) {
      return stored;
    }
    return this.window?.matchMedia?.('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
  }

  private apply(mode: ThemeMode): void {
    const root = this.document.documentElement;
    root.dataset['theme'] = mode;
    root.dataset['bsTheme'] = mode; // Bootstrap's own dark mode, for its components
    root.style.colorScheme = mode;
    const palette = PALETTES[mode];
    root.style.setProperty('--ccsa-background', palette.background);
    // Bootstrap's translucent utilities (`bg-body`) take the channels, not the colour.
    const channels = [1, 3, 5].map((i) => parseInt(palette.background.slice(i, i + 2), 16));
    root.style.setProperty('--ccsa-background-rgb', channels.join(', '));
    root.style.setProperty('--ccsa-surface', palette.surface);
    root.style.setProperty('--ccsa-foreground', palette.foreground);
    root.style.setProperty('--ccsa-muted', palette.muted);
    root.style.setProperty('--ccsa-border', palette.border);
    root.style.setProperty('--ccsa-accent', palette.accent);
    root.style.setProperty('--ccsa-danger', palette.danger);
    root.style.setProperty('--ccsa-syntax-keyword', palette.syntaxKeyword);
    root.style.setProperty('--ccsa-syntax-string', palette.syntaxString);
    root.style.setProperty('--ccsa-syntax-number', palette.syntaxNumber);
    root.style.setProperty('--ccsa-syntax-name', palette.syntaxName);
  }

  private readStored(): ThemeMode | null {
    try {
      const value = this.window?.localStorage.getItem(THEME_STORAGE_KEY);
      return value === 'light' || value === 'dark' ? value : null;
    } catch {
      return null; // storage disabled: fall back to the system preference
    }
  }

  private store(mode: ThemeMode): void {
    try {
      this.window?.localStorage.setItem(THEME_STORAGE_KEY, mode);
    } catch {
      // storage disabled: the choice simply is not remembered
    }
  }
}
