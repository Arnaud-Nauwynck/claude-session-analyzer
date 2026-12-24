import { HttpErrorResponse } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  signal,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NgbProgressbar } from '@ng-bootstrap/ng-bootstrap/progressbar';
import { AgGridAngular } from 'ag-grid-angular';
import type { ColDef, RowClickedEvent } from 'ag-grid-community';
import type { Observable } from 'rxjs';
import { IndexService } from '../../api/api/index.service';
import { JobsService } from '../../api/api/jobs.service';
import type { Job } from '../../api/model/job';
import { formatInstant } from '../../grid/col-defs';
import '../../grid/register-modules';
import { agGridTheme } from '../../theme/ag-theme';
import { ThemeService } from '../../theme/theme.service';
import { JobWatcher, isFinished } from '../patterns/job-watcher';

export interface IngestRun {
  readonly id: number;
  readonly started: string;
  readonly finished: string | null;
  readonly files: number;
  readonly entries: number;
  readonly skippedLines: number;
  readonly driftCount: number;
  readonly durationMs: number | null;
}

export interface DriftFinding {
  readonly version: string;
  readonly kind: string;
  readonly name: string;
  readonly count: number;
  readonly file: string;
  readonly line: number;
  readonly example: string | null;
  readonly acknowledged: boolean;
}

const number = (field: keyof IngestRun, headerName: string): ColDef<IngestRun> => ({
  field,
  headerName,
  type: 'rightAligned',
  filter: 'agNumberColumnFilter',
});

/**
 * Index status: the running jobs with their progress (server-sent events), the last ingest runs,
 * the drift report of one of them, and what secret redaction has masked.
 */
@Component({
  selector: 'app-index-status',
  imports: [AgGridAngular, NgbProgressbar],
  template: `
    <div class="d-flex align-items-center justify-content-between mb-2">
      <h1 class="mb-0">Index status</h1>
      <button
        type="button"
        class="btn btn-sm btn-primary reindex"
        [disabled]="starting() || reindexing()"
        (click)="reindex()"
      >
        Re-index now
      </button>
    </div>
    @if (error()) {
      <div class="alert alert-warning py-1" role="alert">{{ error() }}</div>
    }

    <section aria-label="Jobs" aria-live="polite">
      @for (job of jobs(); track job.id) {
        <div class="card card-body py-2 mb-2" data-testid="job">
          <div class="d-flex justify-content-between">
            <span>{{ job.kind }} job {{ job.id }}</span>
            <span
              class="badge"
              [class.text-bg-primary]="!finished(job)"
              [class.text-bg-success]="job.state === 'SUCCEEDED'"
              [class.text-bg-danger]="job.state === 'FAILED'"
              >{{ job.state }}</span
            >
          </div>
          <!-- Until the total is known the bar is full and animated. -->
          <ngb-progressbar
            class="mt-1"
            [value]="job.total ? job.progress! : 1"
            [max]="job.total || 1"
            [animated]="!finished(job)"
            [striped]="!finished(job)"
            [ariaLabel]="'Progress of job ' + job.id"
          />
          @if (job.total) {
            <small class="text-body-secondary">{{ job.progress }} of {{ job.total }}</small>
          }
          @if (job.error) {
            <small class="text-danger text-break">{{ job.error }}</small>
          }
        </div>
      }
    </section>

    <h2 class="h5 mt-3">Secret redaction</h2>
    @if (status.error()) {
      <div class="alert alert-warning py-1" role="alert">The statistics could not be loaded.</div>
    } @else if (status.hasValue()) {
      @if (status.value()!.redaction?.enabled) {
        <p class="text-body-secondary mb-2">
          {{ status.value()!.redaction!.totalMatches }} matches masked since the server started,
          over {{ status.value()!.sessionCount }} indexed sessions. A text shown twice counts twice.
        </p>
        <div class="table-responsive">
          <table class="table table-sm w-auto" data-testid="redaction">
            <thead>
              <tr>
                <th>Rule</th>
                <th class="text-end">Matches</th>
              </tr>
            </thead>
            <tbody>
              @for (rule of rules(); track rule[0]) {
                <tr>
                  <td>{{ rule[0] }}</td>
                  <td class="text-end">{{ rule[1] }}</td>
                </tr>
              }
            </tbody>
          </table>
        </div>
      } @else {
        <p>Secret redaction is disabled.</p>
      }
    }

    <h2 class="h5 mt-3">Ingest runs</h2>
    <ag-grid-angular
      class="d-block w-100 ccsa-h-20rem"
      data-testid="grid-runs"
      [theme]="gridTheme()"
      [columnDefs]="columns"
      [defaultColDef]="defaultColDef"
      [rowData]="runs.hasValue() ? runs.value() : undefined"
      (rowClicked)="pick($event)"
    />

    @if (selected(); as run) {
      <h2 class="h5 mt-3">Drift report of run {{ run }}</h2>
      <p class="text-body-secondary mb-2">
        Covers the sessions that run read. Click another run to see its report.
      </p>
      @if (drift.error()) {
        <div class="alert alert-warning py-1" role="alert">The report could not be loaded.</div>
      } @else if (drift.hasValue()) {
        @for (group of versions(); track group.version) {
          <h3 class="h6">Claude Code {{ group.version }}</h3>
          <div class="table-responsive">
            <table class="table table-sm" data-testid="drift">
              <thead>
                <tr>
                  <th>Kind</th>
                  <th>Name</th>
                  <th class="text-end">Count</th>
                  <th>First seen</th>
                  <th>Example</th>
                </tr>
              </thead>
              <tbody>
                @for (f of group.findings; track f.kind + f.name) {
                  <tr>
                    <td>{{ f.kind }}</td>
                    <td class="text-break">
                      {{ f.name }}
                      @if (f.acknowledged) {
                        <span class="badge text-bg-secondary">acknowledged</span>
                      }
                    </td>
                    <td class="text-end">{{ f.count }}</td>
                    <td class="text-break">{{ f.file }}:{{ f.line }}</td>
                    <td>{{ f.example }}</td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        } @empty {
          <p>No unknown types or fields.</p>
        }
      }
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class IndexStatusPage {
  private readonly indexApi = inject(IndexService);
  private readonly jobsApi = inject(JobsService);
  private readonly watcher = inject(JobWatcher);
  private readonly theme = inject(ThemeService);
  private readonly destroyRef = inject(DestroyRef);

  private readonly jobsById = signal<ReadonlyMap<number, Job>>(new Map());
  protected readonly jobs = computed(() => [...this.jobsById().values()]);
  protected readonly reindexing = computed(() =>
    this.jobs().some((j) => j.kind === 'reindex' && !isFinished(j)),
  );
  protected readonly starting = signal(false);
  protected readonly error = signal('');
  protected readonly finished = isFinished;

  protected readonly status = rxResource({
    stream: () => this.indexApi.getIndexStatus(),
  });
  /** `[name, matches]` of each active rule, in the server's order. */
  protected readonly rules = computed(() =>
    Object.entries(
      (this.status.hasValue() && this.status.value()!.redaction?.matchesPerRule) || {},
    ),
  );
  protected readonly runs = rxResource({
    stream: () => this.indexApi.getIngestRuns() as Observable<IngestRun[]>,
  });
  /** The run clicked on; null: the newest one with drift, else the newest. */
  private readonly picked = signal<number | null>(null);
  protected readonly selected = computed(() => {
    const runs = this.runs.hasValue() ? this.runs.value()! : [];
    return this.picked() ?? (runs.find((r) => r.driftCount > 0) ?? runs[0])?.id;
  });
  protected readonly drift = rxResource({
    params: () => this.selected(),
    stream: ({ params }) =>
      this.indexApi.getDriftReport({ id: params }) as Observable<{ findings: DriftFinding[] }>,
  });
  /** The findings by version, in the server's order. */
  protected readonly versions = computed(() => {
    const groups = new Map<string, DriftFinding[]>();
    for (const f of this.drift.hasValue() ? this.drift.value()!.findings : []) {
      groups.set(f.version, [...(groups.get(f.version) ?? []), f]);
    }
    return [...groups].map(([version, findings]) => ({ version, findings }));
  });

  protected readonly gridTheme = computed(() => agGridTheme(this.theme.mode()));
  protected readonly defaultColDef: ColDef = { sortable: true, resizable: true, flex: 1 };
  protected readonly columns: ColDef<IngestRun>[] = [
    number('id', 'Run'),
    {
      field: 'started',
      headerName: 'Started (UTC)',
      minWidth: 180,
      valueFormatter: (p) => formatInstant(p.value),
    },
    number('files', 'Files'),
    number('entries', 'Entries'),
    number('skippedLines', 'Skipped lines'),
    number('driftCount', 'Drift'),
    number('durationMs', 'Duration (ms)'),
  ];

  constructor() {
    this.jobsApi
      .getActiveJobs()
      .pipe(takeUntilDestroyed())
      .subscribe({
        next: (jobs) => jobs.forEach((job) => this.watch(job)),
        error: (e: HttpErrorResponse) =>
          this.error.set(`The running jobs could not be loaded (${e.status}).`),
      });
  }

  protected pick(event: RowClickedEvent<IngestRun>): void {
    this.picked.set(event.data?.id ?? null);
  }

  protected reindex(): void {
    this.starting.set(true);
    this.error.set('');
    this.indexApi
      .runIndex()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (job) => {
          this.starting.set(false);
          this.watch(job);
        },
        error: (e: HttpErrorResponse) => {
          this.starting.set(false);
          this.error.set(`The re-index could not be started (${e.status}).`);
        },
      });
  }

  private watch(job: Job): void {
    const id = job.id!;
    if (this.jobsById().has(id)) {
      return;
    }
    this.put(job);
    this.watcher
      .watch(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (update) => this.put(update),
        complete: () => {
          this.picked.set(null);
          this.runs.reload();
          this.status.reload();
        },
        error: (e: Error) => this.error.set(e.message),
      });
  }

  private put(job: Job): void {
    this.jobsById.update((jobs) => new Map(jobs).set(job.id!, job));
  }
}
