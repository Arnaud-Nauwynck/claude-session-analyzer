import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { Router, RouterLink } from '@angular/router';
import { NgbNavChangeEvent, NgbNavModule } from '@ng-bootstrap/ng-bootstrap/nav';
import type { SessionDetail } from '../../api/model/session-detail';
import { BASE_PATH } from '../../api/variables';
import { formatCount, formatDuration, formatInstant } from '../../grid/col-defs';
import { ExtractGrid } from '../../grid/extract-grid';
import type { FilterModel, Row } from '../../grid/grid-model';
import { DigestTab } from './digest-tab';
import { TimelineTab } from './timeline-tab';
import { TokensTab } from './tokens-tab';

export interface SessionTab {
  readonly id: string;
  readonly title: string;
  /** The extract shown as a grid; absent for the tabs with their own view. */
  readonly extract?: string;
}

export const SESSION_TABS: readonly SessionTab[] = [
  { id: 'timeline', title: 'Timeline' },
  { id: 'files', title: 'Files', extract: 'E18' },
  { id: 'commands', title: 'Commands', extract: 'E06' },
  { id: 'tool-calls', title: 'Tool calls', extract: 'E03' },
  { id: 'errors', title: 'Errors', extract: 'E07' },
  { id: 'tasks', title: 'Tasks', extract: 'E09' },
  { id: 'subagents', title: 'Subagents', extract: 'E10' },
  { id: 'plans', title: 'Plans', extract: 'E11' },
  { id: 'tokens', title: 'Tokens' },
  { id: 'digest', title: 'Digest' },
];

/** Header (E01) and tabs of one session. The tab is in the address and only it is rendered. */
@Component({
  selector: 'app-session-detail',
  imports: [NgbNavModule, RouterLink, ExtractGrid, TimelineTab, TokensTab, DigestTab],
  templateUrl: './session-detail.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SessionDetailPage {
  readonly id = input.required<string>();
  readonly tab = input<string>();
  /**
   * Restricts the Files tab to a repo-relative path; a trailing `/` names a directory, `.` the
   * repo itself.
   */
  readonly path = input<string>();

  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly api = `${inject(BASE_PATH) as string}/api/v1`;

  protected readonly tabs = SESSION_TABS;
  protected readonly activeTab = computed(() => {
    const tab = this.tab();
    return SESSION_TABS.some((t) => t.id === tab) ? tab! : SESSION_TABS[0].id;
  });
  protected readonly sessionUrl = computed(() => `/sessions/${encodeURIComponent(this.id())}`);

  /** What the server can filter of `path`, so that "Export all" is restricted too. */
  protected readonly pathFilters = computed((): FilterModel => {
    const path = this.path();
    if (!path || path === '.') {
      return {};
    }
    const type = path.endsWith('/') ? 'startsWith' : 'equals';
    return { repoRelPath: { filterType: 'text', type, filter: path } };
  });
  protected readonly pathRows = computed(() => {
    const path = this.path();
    if (!path) {
      return null;
    }
    return (row: Row): boolean => {
      const file = String(row['repoRelPath'] ?? '');
      if (path === '.') {
        return file !== '' && !file.startsWith('(');
      }
      return path.endsWith('/') ? file.startsWith(path) : file === path;
    };
  });

  protected readonly detail = rxResource({
    params: () => this.sessionUrl(),
    stream: ({ params }) => this.http.get<SessionDetail>(this.api + params),
  });
  protected readonly notFound = computed(
    () => (this.detail.error() as HttpErrorResponse | undefined)?.status === 404,
  );
  protected readonly counts = computed((): Record<string, number> =>
    this.detail.hasValue() ? (this.detail.value()!.rowCounts ?? {}) : {},
  );
  protected readonly countList = computed(() => Object.entries(this.counts()));

  /** The E01 row, formatted for the header. */
  protected readonly header = computed(() => {
    if (!this.detail.hasValue()) {
      return null;
    }
    const row = (this.detail.value()!.session ?? {}) as Record<string, unknown>;
    const text = (name: string) => {
      const value = row[name];
      return Array.isArray(value) ? value.join(', ') : value == null ? '' : String(value);
    };
    const facts: [string, string][] = [
      ['Project', text('project')],
      ['Directory', text('cwd')],
      ['Branch', text('gitBranch')],
      ['Start (UTC)', formatInstant(row['start'])],
      ['End (UTC)', formatInstant(row['end'])],
      ['Duration', formatDuration(row['durationMs'])],
      ['Models', text('models')],
      ['Claude Code', text('ccVersion')],
      ['Input tokens', formatCount(row['inputTokens'])],
      ['Output tokens', formatCount(row['outputTokens'])],
      ['Cache read tokens', formatCount(row['cacheReadTokens'])],
      ['Cache creation tokens', formatCount(row['cacheCreationTokens'])],
    ];
    return {
      title: text('title') || this.id(),
      parent: text('parentSessionId'),
      facts: facts.filter(([, value]) => value),
    };
  });

  protected clearPath(): void {
    void this.router.navigate(['/sessions', this.id(), this.activeTab()]);
  }

  protected select(event: NgbNavChangeEvent<string>): void {
    event.preventDefault(); // the address decides which tab is active
    void this.router.navigate(['/sessions', this.id(), event.nextId], {
      queryParamsHandling: 'preserve',
    });
  }
}
