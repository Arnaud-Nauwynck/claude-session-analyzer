import { ChangeDetectionStrategy, Component } from '@angular/core';
import { Cell } from '../grid/cell-renderers';
import { formatCount } from '../grid/col-defs';

const PARTS = [
  { field: 'scanned', label: 'scanned', style: 'bg-secondary' },
  { field: 'read', label: 'read', style: 'bg-info' },
  { field: 'written', label: 'written', style: 'bg-warning' },
];

/** A stacked mini bar: the shares of scan, read and write events of a row. */
@Component({
  selector: 'app-mix-bar-cell',
  template: `
    @if (mix(); as m) {
      <div
        class="progress-stacked flex-grow-1"
        role="img"
        [style.height.rem]="0.5"
        [title]="m.title"
        [attr.aria-label]="m.title"
      >
        @for (part of m.parts; track part.field) {
          <div class="progress" [attr.data-kind]="part.field" [style.width.%]="part.percent">
            <div class="progress-bar" [class]="part.style"></div>
          </div>
        }
      </div>
    }
  `,
  host: { class: 'd-flex align-items-center h-100' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class MixBarCell extends Cell {
  protected mix() {
    const data = this.params()?.data as Record<string, unknown> | undefined;
    const counts = PARTS.map((p) => Number(data?.[p.field]) || 0);
    const total = counts.reduce((a, b) => a + b, 0);
    if (!total) {
      return null;
    }
    return {
      title: PARTS.map((p, i) => `${formatCount(counts[i])} ${p.label}`).join(', '),
      parts: PARTS.map((p, i) => ({ ...p, percent: (counts[i] * 100) / total })),
    };
  }
}
