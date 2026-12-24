import { DecimalPipe } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  linkedSignal,
  signal,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  NgbNav,
  NgbNavContent,
  NgbNavItem,
  NgbNavItemRole,
  NgbNavLinkBase,
  NgbNavLinkButton,
  NgbNavOutlet,
} from '@ng-bootstrap/ng-bootstrap/nav';
import { AgGridAngular } from 'ag-grid-angular';
import type { ColDef, GetRowIdParams, RowClickedEvent } from 'ag-grid-community';
import type { Observable } from 'rxjs';
import { PatternsService } from '../../api/api/patterns.service';
import type { MatchModeSetting } from '../../api/model/match-mode-setting';
import type { Pattern } from '../../api/model/pattern';
import type { SavedPattern } from '../../api/model/saved-pattern';
import type { Unclassified } from '../../api/model/unclassified';
import type { Row } from '../../grid/grid-model';
import { opensRow, saveBlob } from '../../grid/grid-shared';
import '../../grid/register-modules';
import { TreeCell, TreeState } from '../../grid/tree-cell';
import { agGridTheme } from '../../theme/ag-theme';
import { ThemeService } from '../../theme/theme.service';
import { JobWatcher, isFinished } from './job-watcher';
import { BuiltinCell, EnableCell, JobCell } from './pattern-cells';
import { PatternEditor } from './pattern-editor';
import {
  Draft,
  NEW_DRAFT,
  TrackedJob,
  draftForCommand,
  draftOf,
  errorMessages,
  inputOf,
  patternRows,
  percent,
} from './pattern-model';

/**
 * The tool patterns (E17): the list as a tree of groups, the editor with its live preview, the
 * unclassified commands, the global match mode and YAML import and export. Every change starts a
 * re-match job whose progress shows above the list and in the pattern's row.
 */
@Component({
  selector: 'app-patterns',
  imports: [
    AgGridAngular,
    DecimalPipe,
    NgbNav,
    NgbNavItem,
    NgbNavItemRole,
    NgbNavLinkButton,
    NgbNavLinkBase,
    NgbNavContent,
    NgbNavOutlet,
    PatternEditor,
  ],
  templateUrl: './patterns.html',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PatternsPage {
  private readonly patternsApi = inject(PatternsService);
  private readonly theme = inject(ThemeService);
  private readonly watcher = inject(JobWatcher);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly percent = percent;
  protected readonly gridTheme = computed(() => agGridTheme(this.theme.mode()));

  protected readonly patterns = rxResource({
    stream: () => this.patternsApi.listPatterns(),
  });
  protected readonly tools = rxResource({
    stream: () => this.patternsApi.listTools(),
  });
  protected readonly unclassified = rxResource({
    stream: () => this.patternsApi.listUnclassifiedCommands(),
  });
  protected readonly matchMode = rxResource({
    stream: () => this.patternsApi.getMatchMode(),
  });

  /** The mode the radio buttons show: the server's, or the one being saved. */
  protected readonly shownMode = linkedSignal(() =>
    this.matchMode.hasValue() ? this.matchMode.value()!.mode : undefined,
  );

  private readonly patternList = computed(() =>
    this.patterns.hasValue() ? this.patterns.value()! : [],
  );
  protected readonly toolList = computed(() => (this.tools.hasValue() ? this.tools.value()! : []));
  protected readonly groups = computed(() =>
    [...new Set(this.patternList().flatMap((p) => (p.group ? [p.group] : [])))].sort(),
  );

  protected readonly jobs = signal<readonly TrackedJob[]>([]);
  protected readonly rows = computed(() =>
    this.patterns.hasValue() ? patternRows(this.patternList(), this.jobs()) : undefined,
  );

  /** What the editor starts from; a new object restarts the form. */
  protected readonly seed = signal<Draft>(NEW_DRAFT);
  protected readonly message = signal<string | null>(null);
  protected readonly errors = signal<string[]>([]);
  protected activeTab = 'patterns';

  private readonly tree = new TreeState();
  protected readonly gridOptions = {
    ...this.tree.gridOptions,
    getRowId: (p: GetRowIdParams) => String((p.data as Row)['rowId']),
  };
  protected readonly defaultColDef: ColDef = {
    resizable: true,
    sortable: false,
    cellDataType: false,
  };
  protected readonly columnDefs: ColDef[] = [
    {
      colId: 'name',
      field: 'name',
      headerName: 'Name',
      width: 240,
      pinned: 'left',
      cellRenderer: TreeCell,
      cellRendererParams: { tree: this.tree },
    },
    {
      colId: 'enabled',
      field: 'enabled',
      headerName: 'On',
      width: 80,
      cellRenderer: EnableCell,
      cellRendererParams: {
        toggle: (pattern: Pattern, enabled: boolean, revert: () => void) =>
          this.toggle(pattern, enabled, revert),
      },
    },
    { colId: 'job', field: 'job', headerName: 'Re-match', width: 140, cellRenderer: JobCell },
    { field: 'tool', headerName: 'Tool', width: 110 },
    { field: 'syntax', headerName: 'Syntax', width: 100 },
    {
      field: 'expression',
      headerName: 'Expression',
      width: 260,
      cellClass: 'font-monospace',
      tooltipField: 'expression',
    },
    { field: 'priority', headerName: 'Priority', width: 90 },
    { field: 'builtin', headerName: 'Origin', width: 100, cellRenderer: BuiltinCell },
  ];

  protected newPattern(): void {
    this.seed.set({ ...NEW_DRAFT });
  }

  protected select(event: RowClickedEvent): void {
    const pattern = (event.data as Row | undefined)?.['pattern'] as Pattern | undefined;
    if (pattern && opensRow(event)) {
      this.seed.set(draftOf(pattern));
    }
  }

  protected classify(command: Unclassified): void {
    this.seed.set(draftForCommand(command.tool ?? 'Bash', command.command ?? ''));
  }

  protected onSaved({ pattern, jobId }: SavedPattern): void {
    this.seed.set(draftOf(pattern!));
    this.patterns.reload();
    this.track(jobId!, `Re-matching “${pattern!.name}”`, pattern!.id!);
  }

  protected onDeleted({ id, name, jobId }: { id: number; name: string; jobId: number }): void {
    if (this.seed().id === id) {
      this.newPattern();
    }
    this.patterns.reload();
    this.track(jobId, `Deleting “${name}”`, id);
  }

  private toggle(pattern: Pattern, enabled: boolean, revert: () => void): void {
    this.errors.set([]);
    this.patternsApi
      .updatePattern({
        id: pattern.id!,
        patternInput: {
          ...inputOf(draftOf(pattern)),
          // The stored tool, even where a rule names another one.
          tool: pattern.tool,
          enabled,
        },
      })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (saved) => {
          if (this.seed().id === pattern.id) {
            this.seed.set(draftOf(saved.pattern!));
          }
          this.patterns.reload();
          this.track(saved.jobId!, `Re-matching “${pattern.name}”`, pattern.id!);
        },
        error: (error) => {
          this.errors.set(errorMessages(error));
          revert();
          this.patterns.reload();
        },
      });
  }

  protected setMatchMode(mode: MatchModeSetting.ModeEnum): void {
    const before = this.shownMode();
    this.shownMode.set(mode);
    this.errors.set([]);
    this.patternsApi
      .setMatchMode({ matchModeSetting: { mode } })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: ({ jobId }) => {
          this.matchMode.reload();
          if (jobId != null) {
            this.track(jobId, 'Re-matching every pattern', null);
          }
        },
        error: (error) => {
          this.errors.set(errorMessages(error));
          this.shownMode.set(before);
          this.matchMode.reload();
        },
      });
  }

  protected async importFile(file: HTMLInputElement, replace: boolean): Promise<void> {
    const chosen = file.files?.[0];
    if (!chosen) {
      return;
    }
    const yaml = await chosen.text();
    file.value = ''; // the same file can be chosen again
    this.message.set(null);
    this.errors.set([]);
    this.patternsApi
      .importPatterns({ body: yaml, mode: replace ? 'replace' : 'merge' })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (r) => {
          this.message.set(
            `Imported: ${r.created} created, ${r.updated} updated, ${r.deleted} deleted.`,
          );
          this.newPattern();
          this.patterns.reload();
          if (r.jobId != null) {
            this.track(r.jobId, 'Re-matching the imported patterns', null);
          }
        },
        error: (error) => this.errors.set(errorMessages(error)),
      });
  }

  /** Downloads the YAML through the API client: a plain link could not send the bearer token. */
  protected exportFile(): void {
    this.errors.set([]);
    // Typed as text, but asked for as `application/yaml`, which the client reads as a Blob.
    (this.patternsApi.exportPatterns() as unknown as Observable<Blob>)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (yaml) => saveBlob(yaml, 'patterns.yaml'),
        error: () => this.errors.set(['The patterns could not be exported.']),
      });
  }

  protected dismiss(id: number): void {
    this.jobs.update((jobs) => jobs.filter((j) => j.id !== id));
  }

  private track(id: number, label: string, patternId: number | null): void {
    this.jobs.update((jobs) => [...jobs, { id, label, patternId, job: { id, state: 'QUEUED' } }]);
    const update = (change: Partial<TrackedJob>): void =>
      this.jobs.update((jobs) => jobs.map((j) => (j.id === id ? { ...j, ...change } : j)));
    this.watcher
      .watch(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (job) => {
          update({ job });
          if (isFinished(job)) {
            this.patterns.reload();
            this.tools.reload();
            this.unclassified.reload();
          }
        },
        error: () => update({ lost: true }),
      });
  }
}
