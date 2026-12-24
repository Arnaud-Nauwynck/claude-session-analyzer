/**
 * Colour palettes for the light and dark themes, and the WCAG 2.x contrast checks that guard them.
 * Pure functions only: no Angular or DOM access, so the checks run in unit tests.
 */

export type ThemeMode = 'light' | 'dark';

export interface Palette {
  /** Page background. */
  readonly background: string;
  /** Raised surfaces: top bar, grid chrome, cards. */
  readonly surface: string;
  /** Primary text. */
  readonly foreground: string;
  /** Secondary text (captions, counters). */
  readonly muted: string;
  /** Control and grid borders (non-text UI, WCAG 1.4.11). */
  readonly border: string;
  /** Links, focus rings, active navigation. */
  readonly accent: string;
  /** Destructive actions (delete, reveal). */
  readonly danger: string;
  /** Syntax highlighting of the message viewer. */
  readonly syntaxKeyword: string;
  readonly syntaxString: string;
  readonly syntaxNumber: string;
  readonly syntaxName: string;
}

export const PALETTES: Readonly<Record<ThemeMode, Palette>> = {
  light: {
    background: '#ffffff',
    surface: '#f3f4f6',
    foreground: '#111827',
    muted: '#4b5563',
    border: '#7a8292',
    accent: '#1d4ed8',
    danger: '#b02a37',
    syntaxKeyword: '#8b1fa9',
    syntaxString: '#0b6b2b',
    syntaxNumber: '#9a4a00',
    syntaxName: '#1d4ed8',
  },
  dark: {
    background: '#14161b',
    surface: '#1e2229',
    foreground: '#e5e7eb',
    muted: '#9aa3b2',
    border: '#6b7385',
    accent: '#7aa7ff',
    danger: '#ea868f',
    syntaxKeyword: '#d8a6ff',
    syntaxString: '#86d99a',
    syntaxNumber: '#ffb870',
    syntaxName: '#93b4ff',
  },
};

/** WCAG 2.x AA minimum contrast for normal text. */
export const AA_TEXT_RATIO = 4.5;
/** WCAG 2.x AA minimum contrast for UI components and graphical objects. */
export const AA_NON_TEXT_RATIO = 3;

/** Relative luminance of a `#rrggbb` colour (WCAG 2.x definition). */
export function relativeLuminance(hex: string): number {
  const match = /^#([0-9a-f]{6})$/i.exec(hex);
  if (!match) {
    throw new Error(`expected #rrggbb colour, got ${hex}`);
  }
  const channels = [0, 2, 4].map((offset) => {
    const c = parseInt(match[1].slice(offset, offset + 2), 16) / 255;
    return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
  });
  return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
}

/** Contrast ratio between two colours, from 1 to 21. */
export function contrastRatio(a: string, b: string): number {
  const la = relativeLuminance(a);
  const lb = relativeLuminance(b);
  const [lighter, darker] = la >= lb ? [la, lb] : [lb, la];
  return (lighter + 0.05) / (darker + 0.05);
}

export interface ContrastCheck {
  readonly name: string;
  readonly ratio: number;
  readonly required: number;
  readonly passes: boolean;
}

/** Every foreground/background pair the UI relies on, checked against WCAG AA. */
export function contrastChecks(palette: Palette): ContrastCheck[] {
  const text: [string, string, string][] = [
    ['foreground on background', palette.foreground, palette.background],
    ['foreground on surface', palette.foreground, palette.surface],
    ['muted on background', palette.muted, palette.background],
    ['muted on surface', palette.muted, palette.surface],
    ['accent on background', palette.accent, palette.background],
    ['accent on surface', palette.accent, palette.surface],
    ['danger on background', palette.danger, palette.background],
    ['danger on surface', palette.danger, palette.surface],
    ['syntax keyword on background', palette.syntaxKeyword, palette.background],
    ['syntax string on background', palette.syntaxString, palette.background],
    ['syntax number on background', palette.syntaxNumber, palette.background],
    ['syntax name on background', palette.syntaxName, palette.background],
  ];
  const nonText: [string, string, string][] = [
    ['border on background', palette.border, palette.background],
    ['border on surface', palette.border, palette.surface],
  ];
  const toCheck = (rows: [string, string, string][], required: number): ContrastCheck[] =>
    rows.map(([name, fg, bg]) => {
      const ratio = contrastRatio(fg, bg);
      return { name, ratio, required, passes: ratio >= required };
    });
  return [...toCheck(text, AA_TEXT_RATIO), ...toCheck(nonText, AA_NON_TEXT_RATIO)];
}
