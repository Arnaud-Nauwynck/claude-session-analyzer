import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { ExtractGrid } from '../grid/extract-grid';
import type { FilterModel, Row } from '../grid/grid-model';

/**
 * The columns of the Sessions screen; the rest of E01 starts hidden. Project, branch, start and
 * models carry the filters.
 */
export const SESSION_COLUMNS: readonly string[] = [
  'title',
  'project',
  'gitBranch',
  'start',
  'models',
  'durationMs',
  'inputTokens',
  'outputTokens',
  'cacheReadTokens',
  'cacheCreationTokens',
  'filesChanged',
  'errors',
  'isResumed',
];

/**
 * All sessions (E01), paged by the server. `?project=` (the encoded project directory) restricts
 * the grid to one project, which is how the Projects screen opens it.
 */
@Component({
  selector: 'app-sessions',
  imports: [ExtractGrid, RouterLink],
  template: `
    <h1>Sessions</h1>
    @if (project(); as name) {
      <p class="d-flex align-items-center gap-2" data-testid="project-filter">
        <span class="badge text-bg-secondary text-break">Project: {{ name }}</span>
        <a class="btn btn-sm btn-outline-secondary" routerLink="/sessions">All projects</a>
        <a
          class="btn btn-sm btn-outline-secondary"
          data-testid="files-link"
          [routerLink]="['/projects', name, 'files']"
          >Files</a
        >
      </p>
    }
    <app-extract-grid
      gridId="sessions"
      endpoint="/sessions/query"
      schemaUrl="/extracts/E01/schema"
      [columnsShown]="columns"
      [filters]="filters()"
      (rowOpened)="open($event)"
    />
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SessionsPage {
  /** The `project` query parameter. */
  readonly project = input<string>();

  private readonly router = inject(Router);

  protected readonly columns = SESSION_COLUMNS;
  protected readonly filters = computed((): FilterModel => {
    const project = this.project();
    return project ? { project: { filterType: 'multi', values: [project] } } : {};
  });

  protected open(row: Row): void {
    void this.router.navigate(['/sessions', row['sessionId']]);
  }
}
