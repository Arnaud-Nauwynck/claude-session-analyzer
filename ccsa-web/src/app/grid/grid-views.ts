import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  TemplateRef,
  computed,
  effect,
  inject,
  input,
  linkedSignal,
  output,
  untracked,
  viewChild,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  NgbDropdown,
  NgbDropdownItem,
  NgbDropdownMenu,
  NgbDropdownToggle,
} from '@ng-bootstrap/ng-bootstrap/dropdown';
import { NgbModal, NgbModalRef } from '@ng-bootstrap/ng-bootstrap/modal';
import { Observable } from 'rxjs';
import { ViewsService } from '../api/api/views.service';
import type { View } from '../api/model/view';
import type { StoredState } from './column-state';

/** What a saved view restores. */
export interface SavedState extends StoredState {
  readonly groupBy: readonly string[];
}

/**
 * The "Views" menu of a grid: the named views saved on the server. Without the server the menu is
 * empty and the grid keeps the state of `localStorage`.
 */
@Component({
  selector: 'app-grid-views',
  imports: [NgbDropdown, NgbDropdownToggle, NgbDropdownMenu, NgbDropdownItem],
  template: `
    <div ngbDropdown class="d-inline-block">
      <button type="button" class="btn btn-sm btn-outline-secondary views" ngbDropdownToggle>
        {{ current() ? 'View: ' + current()!.name : 'Views' }}
      </button>
      <div ngbDropdownMenu class="ccsa-scroll-menu">
        @for (view of views(); track view.id) {
          <button
            type="button"
            ngbDropdownItem
            class="view"
            [class.active]="view.id === current()?.id"
            (click)="choose(view)"
          >
            {{ view.name }}
            @if (view.isDefault) {
              <span class="badge text-bg-secondary ms-1">default</span>
            }
          </button>
        } @empty {
          <span class="dropdown-item-text text-body-secondary">
            {{ list.error() ? 'Saved views are unavailable' : 'No saved views' }}
          </span>
        }
        <div class="dropdown-divider"></div>
        <button type="button" ngbDropdownItem class="save-as" (click)="saveAs()">Save as…</button>
        @if (current(); as view) {
          <button type="button" ngbDropdownItem class="overwrite" (click)="overwrite(view)">
            Save changes
          </button>
          <button type="button" ngbDropdownItem class="rename" (click)="rename(view)">
            Rename…
          </button>
          <button type="button" ngbDropdownItem class="set-default" (click)="toggleDefault(view)">
            {{ view.isDefault ? 'Unset default' : 'Set as default' }}
          </button>
          <button type="button" ngbDropdownItem class="delete text-danger" (click)="remove(view)">
            Delete
          </button>
        }
      </div>
    </div>
    @if (failure()) {
      <span class="text-danger small ms-2" role="alert">{{ failure() }}</span>
    }

    <ng-template #nameDialog let-modal>
      <form (submit)="$event.preventDefault(); modal.close(name.value)">
        <div class="modal-header">
          <h5 class="modal-title">{{ dialogTitle }}</h5>
          <button type="button" class="btn-close" aria-label="Close" (click)="modal.dismiss()">
          </button>
        </div>
        <div class="modal-body">
          <label class="form-label" for="view-name">Name</label>
          <input
            #name
            ngbAutofocus
            id="view-name"
            class="form-control view-name"
            maxlength="128"
            required
            [value]="dialogName"
          />
        </div>
        <div class="modal-footer">
          <button type="button" class="btn btn-outline-secondary" (click)="modal.dismiss()">
            Cancel
          </button>
          <button type="submit" class="btn btn-primary">Save</button>
        </div>
      </form>
    </ng-template>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class GridViews {
  readonly gridId = input.required<string>();
  /** The present state of the grid; null while there is no grid. */
  readonly capture = input.required<() => SavedState | null>();
  /** A view was chosen. */
  readonly applied = output<SavedState>();
  /** The grid has a default view; emitted once, when the views are first loaded. */
  readonly defaultLoaded = output<SavedState>();

  private readonly viewsApi = inject(ViewsService);
  private readonly modal = inject(NgbModal);
  private readonly destroyRef = inject(DestroyRef);
  private readonly nameDialog = viewChild.required<TemplateRef<unknown>>('nameDialog');
  private dialog: NgbModalRef | null = null;
  protected dialogTitle = '';
  protected dialogName = '';

  protected readonly list = rxResource({
    params: () => this.gridId(),
    stream: ({ params }) => this.viewsApi.listViews({ gridId: params }),
  });
  protected readonly views = computed(() => (this.list.hasValue() ? this.list.value()! : []));
  private readonly currentId = linkedSignal({
    source: () => this.gridId(),
    computation: (): number | null => null,
  });
  protected readonly current = computed(
    () => this.views().find((v) => v.id === this.currentId()) ?? null,
  );
  protected readonly failure = linkedSignal({
    source: () => this.gridId(),
    computation: () => '',
  });

  /** The grid whose default view was already looked for. */
  private defaultedFor: string | null = null;

  constructor() {
    this.destroyRef.onDestroy(() => this.dialog?.dismiss());
    effect(() => {
      const gridId = this.gridId();
      if (!this.list.hasValue() || this.defaultedFor === gridId) {
        return;
      }
      const view = this.list.value()!.find((v) => v.isDefault);
      this.defaultedFor = gridId;
      if (view) {
        untracked(() => {
          this.currentId.set(view.id!);
          this.defaultLoaded.emit(stateOf(view));
        });
      }
    });
  }

  protected choose(view: View): void {
    this.currentId.set(view.id!);
    this.applied.emit(stateOf(view));
  }

  protected saveAs(): void {
    this.askName('Save view as', '', (name) => {
      const state = this.capture()();
      if (state) {
        this.send(
          this.viewsApi.createView({
            viewInput: { gridId: this.gridId(), name, state: toApi(state), isDefault: false },
          }),
        );
      }
    });
  }

  protected overwrite(view: View): void {
    const state = this.capture()();
    if (state) {
      this.update(view, { state: toApi(state) });
    }
  }

  protected rename(view: View): void {
    this.askName('Rename view', view.name!, (name) => this.update(view, { name }));
  }

  protected toggleDefault(view: View): void {
    this.update(view, { isDefault: !view.isDefault });
  }

  protected remove(view: View): void {
    if (window.confirm(`Delete the view "${view.name}"?`)) {
      this.send(this.viewsApi.deleteView({ id: view.id! }));
    }
  }

  private update(view: View, change: Partial<View>): void {
    const { name, state, isDefault } = { ...view, ...change };
    this.send(this.viewsApi.updateView({ id: view.id!, viewInput: { name, state, isDefault } }));
  }

  private askName(title: string, initial: string, done: (name: string) => void): void {
    this.dialogTitle = title;
    this.dialogName = initial;
    this.dialog = this.modal.open(this.nameDialog());
    this.dialog.result.then(
      (name: string) => {
        if (name.trim()) {
          done(name.trim());
        }
      },
      () => {}, // dismissed
    );
  }

  /** Sends a change and reads the list again; a returned view becomes the current one. */
  private send(request: Observable<unknown>): void {
    this.failure.set('');
    request.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (view) => {
        const id = (view as View | null)?.id;
        if (id !== undefined) {
          this.currentId.set(id);
        }
        this.list.reload();
      },
      error: (e: HttpErrorResponse) =>
        this.failure.set(
          e.status === 409
            ? 'A view with that name already exists.'
            : `The view could not be saved (${e.status}).`,
        ),
    });
  }
}

function stateOf(view: View): SavedState {
  return {
    columns: (view.state?.columnState ?? []) as unknown as SavedState['columns'],
    filters: (view.state?.filterModel ?? {}) as Record<string, unknown>,
    groupBy: view.state?.groupBy ?? [],
  };
}

function toApi(state: SavedState): NonNullable<View['state']> {
  return {
    columnState: state.columns as unknown as Array<Record<string, object>>,
    filterModel: state.filters as Record<string, object>,
    groupBy: [...state.groupBy],
  };
}
