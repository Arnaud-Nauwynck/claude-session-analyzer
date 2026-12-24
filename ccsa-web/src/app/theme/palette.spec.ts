/// <reference types="node" />
import { readFileSync } from 'node:fs';
import {
  AA_TEXT_RATIO,
  PALETTES,
  Palette,
  contrastChecks,
  contrastRatio,
  relativeLuminance,
} from './palette';

describe('WCAG contrast', () => {
  it('matches known reference ratios', () => {
    expect(contrastRatio('#000000', '#ffffff')).toBeCloseTo(21, 5);
    expect(contrastRatio('#777777', '#ffffff')).toBeCloseTo(4.48, 2);
    expect(relativeLuminance('#ffffff')).toBeCloseTo(1, 5);
  });

  it('rejects malformed colours', () => {
    expect(() => relativeLuminance('white')).toThrow();
    expect(() => relativeLuminance('#fff')).toThrow();
  });

  it.each(['light', 'dark'] as const)('meets WCAG AA in the %s theme', (mode) => {
    const failing = contrastChecks(PALETTES[mode]).filter((check) => !check.passes);
    expect(failing.map((c) => `${c.name}: ${c.ratio.toFixed(2)} < ${c.required}`)).toEqual([]);
  });
});

/** The palette colour that a rule of styles.css gives to a Bootstrap custom property. */
function mappedColour(palette: Palette, selector: string, property: string): string {
  const css = readFileSync('src/styles.css', 'utf8');
  const start = css.indexOf(`\n${selector} {`);
  const rule = start < 0 ? '' : css.slice(start, css.indexOf('}', start));
  const name = new RegExp(`\\s${property}: var\\(--ccsa-([a-z]+)\\)(?: !important)?;`).exec(rule)?.[1];
  if (!name) {
    throw new Error(`${selector} does not map ${property} to a --ccsa-* colour`);
  }
  return palette[name as keyof Palette];
}

describe.each(['light', 'dark'] as const)('Bootstrap colours in the %s theme', (mode) => {
  const palette = PALETTES[mode];

  it.each([
    ['.btn-outline-secondary', '--bs-btn-color'],
    ['.btn-outline-primary', '--bs-btn-color'],
    ['.btn-outline-danger', '--bs-btn-color'],
    ['.nav', '--bs-nav-link-color'],
    ['.text-danger', 'color'],
  ])('%s text meets WCAG AA on the page and the top bar', (selector, property) => {
    const text = mappedColour(palette, selector, property);
    expect(contrastRatio(text, palette.background)).toBeGreaterThanOrEqual(AA_TEXT_RATIO);
    expect(contrastRatio(text, palette.surface)).toBeGreaterThanOrEqual(AA_TEXT_RATIO);
  });

  it.each([
    ['.btn-outline-secondary', 'hover'],
    ['.btn-outline-secondary', 'active'],
    ['.btn-outline-primary', 'hover'],
    ['.btn-outline-primary', 'active'],
    ['.btn-outline-danger', 'hover'],
    ['.btn-outline-danger', 'active'],
  ])('%s text meets WCAG AA when %s', (selector, state) => {
    const text = mappedColour(palette, selector, `--bs-btn-${state}-color`);
    const background = mappedColour(palette, selector, `--bs-btn-${state}-bg`);
    expect(contrastRatio(text, background)).toBeGreaterThanOrEqual(AA_TEXT_RATIO);
  });
});
