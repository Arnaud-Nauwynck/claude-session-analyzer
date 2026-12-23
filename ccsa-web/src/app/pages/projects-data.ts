/** What the Projects screen reads: the projects, and the most used tool patterns of each. */
import { EMPTY, Observable, expand, map, reduce } from 'rxjs';
import type { PatternStatsService } from '../api/api/pattern-stats.service';
import type { ProjectItem } from '../api/model/project-item';

export interface PatternCalls {
  readonly pattern: string;
  readonly calls: number;
}

export interface ProjectRow extends ProjectItem {
  readonly name: string;
  readonly topPatterns: readonly PatternCalls[];
}

export const TOP_PATTERNS = 3;
/** The largest block the server returns. */
const BLOCK = 1000;

interface StatsPage {
  readonly rows: { project: string; pattern: string; calls: number }[];
  readonly lastRow: number;
}

/** The first patterns of each project by calls, keyed by encoded project directory. */
export function topPatterns(
  stats: PatternStatsService,
): Observable<ReadonlyMap<string, PatternCalls[]>> {
  const block = (startRow: number) =>
    stats
      .queryPatternStats({
        groupBy: ['project', 'pattern'],
        gridRequest: {
          startRow,
          endRow: startRow + BLOCK,
          sortModel: [{ colId: 'calls', sort: 'desc' }],
          filterModel: {},
        },
      })
      .pipe(map((page) => ({ ...(page as unknown as StatsPage), next: startRow + BLOCK })));
  return block(0).pipe(
    expand((page) => (page.rows.length && page.next < page.lastRow ? block(page.next) : EMPTY)),
    reduce((top, page) => {
      for (const { project, pattern, calls } of page.rows) {
        const list = top.get(project) ?? [];
        if (list.length < TOP_PATTERNS) {
          top.set(project, [...list, { pattern, calls }]);
        }
      }
      return top;
    }, new Map<string, PatternCalls[]>()),
  );
}

export function projectRows(
  projects: readonly ProjectItem[],
  patterns: ReadonlyMap<string, PatternCalls[]>,
): ProjectRow[] {
  return projects.map((p) => ({
    ...p,
    name: p.displayName || p.cwd || p.encodedDir || '',
    topPatterns: patterns.get(p.encodedDir ?? '') ?? [],
  }));
}
