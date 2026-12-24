import { ChangeDetectionStrategy, Component } from '@angular/core';
import type { ICellRendererParams } from 'ag-grid-community';
import type { Pattern } from '../../api/model/pattern';
import { Cell } from '../../grid/cell-renderers';
import type { Row } from '../../grid/grid-model';
import { TrackedJob, percent } from './pattern-model';

export interface EnableCellParams extends ICellRendererParams {
  /** {@code revert} puts the switch back when the change fails. */
  toggle: (pattern: Pattern, enabled: boolean, revert: () => void) => void;
}

/** The on/off switch of a pattern row; group rows have none. */
@Component({
  selector: 'app-pattern-enable-cell',
  template: `
    @if (pattern(); as p) {
      <div class="form-check form-switch d-flex align-items-center mb-0">
        <input
          #box
          type="checkbox"
          role="switch"
          class="form-check-input mt-0"
          [attr.aria-label]="'Enable ' + p.name"
          [checked]="p.enabled"
          (change)="toggle(p, box)"
        />
      </div>
    }
  `,
  host: { class: 'd-flex align-items-center h-100' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class EnableCell extends Cell<EnableCellParams> {
  protected pattern(): Pattern | undefined {
    return (this.params()?.data as Row | undefined)?.['pattern'] as Pattern | undefined;
  }

  protected toggle(pattern: Pattern, box: HTMLInputElement): void {
    // The binding does not change after a failure, so it would leave the box as clicked.
    this.params()?.toggle(pattern, box.checked, () => (box.checked = !!pattern.enabled));
  }
}

@Component({
  selector: 'app-builtin-cell',
  template: `
    @if (params()?.value) {
      <span class="badge text-bg-secondary">built-in</span>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class BuiltinCell extends Cell {}

/** The re-match progress of a pattern. */
@Component({
  selector: 'app-job-cell',
  template: `
    @if (tracked(); as t) {
      @if (t.job.state === 'SUCCEEDED') {
        <span class="badge text-bg-success">re-matched</span>
      } @else if (t.job.state === 'FAILED' || t.lost) {
        <span class="badge text-bg-danger" [title]="t.job.error ?? ''">failed</span>
      } @else {
        <span class="small">re-matching {{ percent(t.job) }}%</span>
      }
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class JobCell extends Cell {
  protected readonly percent = percent;

  protected tracked(): TrackedJob | undefined {
    return (this.params()?.data as Row | undefined)?.['job'] as TrackedJob | undefined;
  }
}
