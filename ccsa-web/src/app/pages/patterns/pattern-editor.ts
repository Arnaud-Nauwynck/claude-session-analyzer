import { DecimalPipe, PercentPipe } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  input,
  linkedSignal,
  output,
  signal,
} from '@angular/core';
import { takeUntilDestroyed, toObservable } from '@angular/core/rxjs-interop';
import {
  NgbDropdown,
  NgbDropdownItem,
  NgbDropdownMenu,
  NgbDropdownToggle,
} from '@ng-bootstrap/ng-bootstrap/dropdown';
import { AgGridAngular } from 'ag-grid-angular';
import type { ColDef } from 'ag-grid-community';
import { catchError, debounceTime, distinctUntilChanged, map, of, switchMap } from 'rxjs';
import { PatternsService } from '../../api/api/patterns.service';
import type { Preview } from '../../api/model/preview';
import type { SavedPattern } from '../../api/model/saved-pattern';
import type { ToolCount } from '../../api/model/tool-count';
import { CommandCell, StatusCell } from '../../grid/cell-renderers';
import { formatInstant } from '../../grid/col-defs';
import '../../grid/register-modules';
import { agGridTheme } from '../../theme/ag-theme';
import { ThemeService } from '../../theme/theme.service';
import {
  Draft,
  ResultFilter,
  SYNTAXES,
  Syntax,
  defaultField,
  errorMessages,
  inputOf,
  ruleTool,
  withTool,
} from './pattern-model';

export const PREVIEW_DEBOUNCE_MS = 300;

interface PreviewState {
  /** The request the result answers. */
  readonly key: string;
  readonly preview?: Preview;
  readonly errors?: string[];
}

/** The form of one pattern with its live preview. A new `seed` object restarts the form. */
@Component({
  selector: 'app-pattern-editor',
  imports: [
    AgGridAngular,
    DecimalPipe,
    PercentPipe,
    NgbDropdown,
    NgbDropdownToggle,
    NgbDropdownMenu,
    NgbDropdownItem,
  ],
  templateUrl: './pattern-editor.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PatternEditor {
  readonly seed = input.required<Draft>();
  readonly tools = input<ToolCount[]>([]);
  readonly groups = input<string[]>([]);

  readonly saved = output<SavedPattern>();
  readonly deleted = output<{ id: number; name: string; jobId: number }>();

  private readonly patternsApi = inject(PatternsService);
  private readonly theme = inject(ThemeService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly syntaxes = SYNTAXES;
  protected readonly gridTheme = computed(() => agGridTheme(this.theme.mode()));

  protected readonly draft = linkedSignal(() => this.seed());
  protected readonly saving = linkedSignal(() => (this.seed(), false));
  protected readonly confirmDelete = linkedSignal(() => (this.seed(), false));
  protected readonly saveErrors = linkedSignal<string[]>(() => (this.seed(), []));

  protected readonly example = computed(
    () => SYNTAXES.find((s) => s.value === this.draft().syntax)?.example ?? '',
  );
  protected readonly effectiveTool = computed(() => inputOf(this.draft()).tool ?? '');
  protected readonly fieldHint = computed(() => {
    if (this.draft().syntax === 'JSONPATH') {
      return 'given by the path';
    }
    const field = defaultField(this.effectiveTool());
    return field ? `${field} (default)` : 'default of the tool';
  });

  /** What the preview depends on; '' while there is nothing to preview. */
  private readonly previewKey = computed(() => {
    const { expression, syntax, tool, field, resultFilter } = inputOf(this.draft());
    return expression?.trim()
      ? JSON.stringify({ expression, syntax, tool, field, resultFilter, priority: 0 })
      : '';
  });
  private readonly result = signal<PreviewState>({ key: '' });
  protected readonly stale = computed(() => this.previewKey() !== this.result().key);
  protected readonly preview = computed(() =>
    this.previewKey() ? this.result().preview : undefined,
  );
  protected readonly previewErrors = computed(() =>
    this.previewKey() && !this.stale() ? (this.result().errors ?? []) : [],
  );
  protected readonly samples = computed(() => this.preview()?.samples ?? []);

  protected readonly sampleColumns: ColDef[] = [
    {
      field: 'ts',
      headerName: 'Time (UTC)',
      width: 170,
      valueFormatter: (p) => formatInstant(p.value),
    },
    { field: 'tool', headerName: 'Tool', width: 100 },
    {
      field: 'input',
      headerName: 'Input',
      flex: 1,
      minWidth: 260,
      cellRenderer: CommandCell,
    },
    { field: 'status', headerName: 'Status', width: 110, cellRenderer: StatusCell },
    { field: 'sessionId', headerName: 'Session', width: 130 },
    { field: 'agentId', headerName: 'Agent', width: 110 },
  ];
  protected readonly defaultColDef: ColDef = { resizable: true, cellDataType: false };

  constructor() {
    toObservable(this.previewKey)
      .pipe(
        debounceTime(PREVIEW_DEBOUNCE_MS),
        distinctUntilChanged(),
        switchMap((key) =>
          key
            ? this.patternsApi.previewPattern({ patternInput: JSON.parse(key) }).pipe(
                map((preview) => ({ key, preview }) as PreviewState),
                catchError((error) => of<PreviewState>({ key, errors: errorMessages(error) })),
              )
            : of<PreviewState>({ key }),
        ),
        takeUntilDestroyed(),
      )
      .subscribe((state) => this.result.set(state));
  }

  protected set(patch: Partial<Draft>): void {
    this.draft.update((d) => ({ ...d, ...patch }));
    this.saveErrors.set([]);
  }

  protected setTool(tool: string): void {
    this.draft.update((d) => withTool(d, tool.trim()));
  }

  protected setSyntax(syntax: string): void {
    this.set({ syntax: syntax as Syntax });
  }

  protected setExpression(expression: string): void {
    const rule = this.draft().syntax === 'RULE' ? ruleTool(expression) : null;
    this.set(rule ? { expression, tool: rule } : { expression });
  }

  protected setResultFilter(filter: string): void {
    this.set({ resultFilter: filter as ResultFilter });
  }

  protected setPriority(value: string): void {
    this.set({ priority: Math.trunc(Number(value)) || 0 });
  }

  protected save(event: Event): void {
    event.preventDefault();
    const draft = this.draft();
    if (this.saving() || !draft.name.trim() || !draft.expression.trim()) {
      return;
    }
    const seed = this.seed();
    this.saving.set(true);
    this.saveErrors.set([]);
    const body = inputOf(draft);
    const request =
      draft.id === null
        ? this.patternsApi.createPattern({ patternInput: body })
        : this.patternsApi.updatePattern({ id: draft.id, patternInput: body });
    request.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (saved) => {
        this.saving.set(false);
        this.saved.emit(saved);
      },
      error: (error) => {
        // Another pattern may be in the form by now.
        if (this.seed() === seed) {
          this.saving.set(false);
          this.saveErrors.set(errorMessages(error));
        }
      },
    });
  }

  protected remove(): void {
    const { id, name } = this.seed();
    if (id === null) {
      return;
    }
    if (!this.confirmDelete()) {
      this.confirmDelete.set(true);
      return;
    }
    this.confirmDelete.set(false);
    this.patternsApi
      .deletePattern({ id })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: ({ jobId }) => this.deleted.emit({ id, name, jobId }),
        error: (error) => this.saveErrors.set(errorMessages(error)),
      });
  }
}
