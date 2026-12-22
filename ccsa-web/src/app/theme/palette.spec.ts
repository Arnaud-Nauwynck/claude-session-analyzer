import { PALETTES, contrastChecks, contrastRatio, relativeLuminance } from './palette';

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
