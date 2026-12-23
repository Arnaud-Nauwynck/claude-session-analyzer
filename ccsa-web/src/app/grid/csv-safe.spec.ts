import { csvSafe } from './csv-safe';

describe('csvSafe', () => {
  it('neutralises formulas but not numbers', () => {
    expect(csvSafe('=HYPERLINK("x")')).toBe('\'=HYPERLINK("x")');
    expect(csvSafe('@SUM(A1)')).toBe("'@SUM(A1)");
    expect(csvSafe('-rf /')).toBe("'-rf /");
    expect(csvSafe('-12.5')).toBe('-12.5');
    expect(csvSafe(-3)).toBe(-3);
    expect(csvSafe(null)).toBeNull();
    expect(csvSafe('a=b')).toBe('a=b');
  });
});
