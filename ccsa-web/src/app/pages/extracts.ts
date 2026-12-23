import { ChangeDetectionStrategy, Component, inject, input } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { Router } from '@angular/router';
import { ExtractsService } from '../api/api/extracts.service';
import type { Row } from '../grid/grid-model';
import { GroupedGrid } from '../grid/grouped-grid';

/**
 * Any extract across sessions: the dropdown picks it, the address names it, and one generic
 * grid shows it, with group-by and export. Each extract keeps its own column state.
 */
@Component({
  selector: 'app-extracts',
  imports: [GroupedGrid],
  template: `
    <h1>Extract explorer</h1>
    <div class="row g-2 align-items-center mb-2">
      <label class="col-auto col-form-label" for="extract">Extract</label>
      <div class="col-auto">
        <select
          id="extract"
          class="form-select form-select-sm"
          (change)="choose($any($event.target).value)"
        >
          @for (extract of extracts.hasValue() ? extracts.value() : []; track extract.id) {
            <option [value]="extract.id" [selected]="extract.id === extractId()">
              {{ extract.id }} – {{ extract.title }}
            </option>
          }
        </select>
      </div>
    </div>
    @if (extracts.error()) {
      <div class="alert alert-warning py-1" role="alert">
        The list of extracts could not be loaded.
      </div>
    }
    <!-- A new grid per extract: columns, groups and column state belong to one extract. -->
    @for (id of [extractId()]; track id) {
      <app-grouped-grid
        [gridId]="'extract-' + id"
        [endpoint]="'/extracts/' + id + '/query'"
        [schemaUrl]="'/extracts/' + id + '/schema'"
        (rowOpened)="open($event)"
      />
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ExtractsPage {
  /** The route parameter. */
  readonly extractId = input.required<string>();

  private readonly extractsApi = inject(ExtractsService);
  private readonly router = inject(Router);

  protected readonly extracts = rxResource({
    stream: () => this.extractsApi.listExtracts(),
  });

  protected choose(id: string): void {
    // Without the query: the groups of one extract mean nothing in another.
    void this.router.navigate(['/extracts', id]);
  }

  protected open(row: Row): void {
    if (row['sessionId']) {
      void this.router.navigate(['/sessions', row['sessionId']]);
    }
  }
}
