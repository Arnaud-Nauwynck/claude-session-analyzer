import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';
import {
  NgbDropdown,
  NgbDropdownItem,
  NgbDropdownMenu,
  NgbDropdownToggle,
} from '@ng-bootstrap/ng-bootstrap/dropdown';
import { headerName } from './col-defs';

/** Chooses an ordered list of columns: one chip per level, and a menu to add another. */
@Component({
  selector: 'app-group-by-chips',
  imports: [NgbDropdown, NgbDropdownToggle, NgbDropdownMenu, NgbDropdownItem],
  template: `
    <div class="d-flex flex-wrap align-items-center gap-2" role="group" aria-label="Group by">
      <span class="text-body-secondary">Group by</span>
      @for (name of selected(); track name; let i = $index) {
        <span class="btn-group btn-group-sm" [attr.data-chip]="name">
          @if (i > 0) {
            <button
              type="button"
              class="btn btn-outline-secondary move"
              [attr.aria-label]="'Move ' + label(name) + ' one level up'"
              title="Move one level up"
              (click)="moveUp(i)"
            >
              ‹
            </button>
          }
          <span class="btn btn-secondary pe-none">{{ label(name) }}</span>
          <button
            type="button"
            class="btn btn-outline-secondary remove"
            [attr.aria-label]="'Stop grouping by ' + label(name)"
            title="Remove"
            (click)="remove(name)"
          >
            ×
          </button>
        </span>
      }
      @if (rest().length) {
        <div ngbDropdown>
          <button type="button" class="btn btn-sm btn-outline-secondary add" ngbDropdownToggle>
            Add column
          </button>
          <div ngbDropdownMenu class="ccsa-scroll-menu">
            @for (name of rest(); track name) {
              <button type="button" ngbDropdownItem [attr.data-column]="name" (click)="add(name)">
                {{ label(name) }}
              </button>
            }
          </div>
        </div>
      }
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class GroupByChips {
  /** The groupable column names. */
  readonly available = input.required<readonly string[]>();
  /** The chosen ones, outermost level first. */
  readonly selected = input.required<readonly string[]>();
  readonly selectedChange = output<readonly string[]>();

  protected readonly rest = computed(() =>
    this.available().filter((name) => !this.selected().includes(name)),
  );
  protected readonly label = headerName;

  protected add(name: string): void {
    this.selectedChange.emit([...this.selected(), name]);
  }

  protected remove(name: string): void {
    this.selectedChange.emit(this.selected().filter((n) => n !== name));
  }

  protected moveUp(index: number): void {
    const next = [...this.selected()];
    next.splice(index - 1, 2, next[index], next[index - 1]);
    this.selectedChange.emit(next);
  }
}
