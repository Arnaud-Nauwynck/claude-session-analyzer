import { buildColDefs, formatCount, formatDuration, formatInstant } from './col-defs';
import { lastRowOf, toServerFilterModel } from './grid-model';
import { E01_SCHEMA, E03_SCHEMA } from './testing/schemas';

const byId = (defs: ReturnType<typeof buildColDefs>, id: string) =>
  defs.find((d) => d.colId === id)!;

describe('grid wire model', () => {
  it('cuts date operands to the day, also inside combined filters', () => {
    const model = toServerFilterModel({
      ts: {
        filterType: 'date',
        operator: 'OR',
        conditions: [
          { filterType: 'date', type: 'equals', dateFrom: '2026-01-02 00:00:00', dateTo: null },
          {
            filterType: 'date',
            type: 'inRange',
            dateFrom: '2026-02-01 00:00:00',
            dateTo: '2026-02-03 00:00:00',
          },
        ],
      },
    });
    expect(model['ts'].conditions![0].dateFrom).toBe('2026-01-02');
    expect(model['ts'].conditions![1].dateTo).toBe('2026-02-03');
  });

  it('lets fixed filters win over the user', () => {
    const fixed = { project: { filterType: 'text', type: 'equals', filter: 'a' } };
    const user = { project: { filterType: 'text', type: 'contains', filter: 'b' } };
    expect(toServerFilterModel(user, fixed)).toEqual(fixed);
    expect(toServerFilterModel(null)).toEqual({});
  });

  it('infers the last row while the server is still counting', () => {
    const rows = [{}, {}];
    expect(lastRowOf({ rows, lastRow: 7 }, 0, 100)).toBe(7);
    expect(lastRowOf({ rows, lastRow: -1 }, 100, 200)).toBe(102);
    expect(lastRowOf({ rows, lastRow: -1 }, 0, 2)).toBeUndefined();
  });
});

describe('column definitions', () => {
  it('maps E03 types to filters and renderers', () => {
    const defs = buildColDefs(E03_SCHEMA, { openRawEntry: () => undefined });
    expect(defs.length).toBe(E03_SCHEMA.length);
    expect(byId(defs, 'tool').filter).toBe('agTextColumnFilter');
    expect(byId(defs, 'resultBytes').filter).toBe('agNumberColumnFilter');
    expect(byId(defs, 'ts').filter).toBe('agDateColumnFilter');
    expect(byId(defs, 'input').filter).toBe(false);
    expect(byId(defs, 'input').sortable).toBe(false);
    // No multi filter yet: the server takes text filters on enums only.
    expect(byId(defs, 'status').filter).toBe('agTextColumnFilter');
    expect(byId(defs, 'isError').filter).toBe(false);
    expect(byId(defs, 'status').cellRenderer).toBeDefined();
    expect(byId(defs, 'entryUuid').cellRenderer).toBeDefined();
    expect(byId(defs, 'filePath').cellRendererParams).toEqual({
      absoluteField: undefined,
      relativeField: 'repoRelativePath',
    });
    expect(byId(defs, 'repoRelativePath').hide).toBe(true);
  });

  it('uses the custom multi filter when one is given, and none on fixed columns', () => {
    const multi = class {};
    const defs = buildColDefs(E03_SCHEMA, {
      multiFilter: multi,
      fixedFilters: { tool: { filterType: 'text', type: 'equals', filter: 'Bash' } },
    });
    expect(byId(defs, 'status').filter).toBe(multi);
    expect(byId(defs, 'isError').filter).toBe(multi);
    expect(byId(defs, 'tool').filter).toBe(false);
  });

  it('formats E01 durations and token counts', () => {
    const defs = buildColDefs(E01_SCHEMA);
    const format = (id: string, value: unknown) =>
      (byId(defs, id).valueFormatter as (p: { value: unknown }) => string)({ value });
    expect(format('inputTokens', 1234567)).toBe('1,234,567');
    expect(format('durationMs', 3_723_000)).toBe('1 h 2 min');
    expect(format('start', '2026-01-02T03:04:05.678Z')).toBe('2026-01-02 03:04:05');
    expect(format('models', ['a', 'b'])).toBe('a, b');
    expect(formatDuration(12)).toBe('12 ms');
    expect(formatDuration(2500)).toBe('2.5 s');
    expect(formatCount(null)).toBe('');
    expect(formatInstant(null)).toBe('');
  });

  it('builds the columns of a grouped view', () => {
    const schema = E03_SCHEMA.map((c) =>
      c.name === 'latencyMs' ? { ...c, aggregations: ['P95' as const] } : c,
    );
    const defs = buildColDefs(schema, { groupBy: ['tool'] });
    expect(defs.map((d) => d.colId)).toEqual(['tool', 'latencyMs_p95', 'count']);
    expect(byId(defs, 'count').filter).toBe(false);
  });
});
