/** What the Projects screen reads: the projects, and the most used tool patterns of each. */
import { HttpClient } from '@angular/common/http';
import { EMPTY, Observable, expand, map, reduce } from 'rxjs';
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
  http: HttpClient,
  api: string,
): Observable<ReadonlyMap<string, PatternCalls[]>> {
  const block = (startRow: number) =>
    http
      .post<StatsPage>(
        `${api}/stats/patterns/query`,
        {
          startRow,
          endRow: startRow + BLOCK,
          sortModel: [{ colId: 'calls', sort: 'desc' }],
          filterModel: {},
        },
        { params: { groupBy: ['project', 'pattern'] } },
      )
      .pipe(map((page) => ({ ...page, next: startRow + BLOCK })));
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
