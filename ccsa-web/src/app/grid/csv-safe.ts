/**
 * The browser side of the server's CSV rule (ccsa.core.text.Csv): a text starting with a character
 * a spreadsheet reads as a formula is prefixed with a quote. Numbers are left alone.
 */
const FORMULA_START = /^[=+\-@\t\r]/;
const NUMBER = /^[+-]?\d+(\.\d+)?([eE][+-]?\d+)?$/;

export function csvSafe<T>(value: T): T | string {
  return typeof value === 'string' && FORMULA_START.test(value) && !NUMBER.test(value)
    ? `'${value}`
    : value;
}
