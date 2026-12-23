import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { SessionsService } from '../../api/api/sessions.service';
import { formatInstant } from '../../grid/col-defs';
import { ExtractGrid } from '../../grid/extract-grid';
import type { Row } from '../../grid/grid-model';
import { LazyMessageViewer } from '../../viewer/lazy-message-viewer';

interface Plan {
  readonly text: string;
  readonly accepted: boolean;
  readonly time: string;
  readonly agentId: string;
  readonly file: string;
}

/** The plans of the session (E11): each one rendered as Markdown, then the grid of all rows. */
@Component({
  selector: 'app-plans-tab',
  imports: [ExtractGrid, LazyMessageViewer],
  template: `
    @if (rows.error()) {
      <div class="alert alert-warning" role="alert">The plans could not be loaded.</div>
    } @else if (!rows.hasValue()) {
      <p role="status">Loading…</p>
    } @else if (!plans().length) {
      <p class="text-body-secondary empty-state">This session has no plans.</p>
    }
    @for (plan of plans(); track $index) {
      <section class="card mb-2 plan">
        <div class="card-header d-flex flex-wrap align-items-center gap-2 small">
          <strong>Plan {{ $index + 1 }}</strong>
          <span class="badge" [class]="plan.accepted ? 'text-bg-success' : 'text-bg-secondary'">
            {{ plan.accepted ? 'Accepted' : 'Not accepted' }}
          </span>
          <span>{{ plan.time }}</span>
          @if (plan.agentId) {
            <span>Subagent {{ plan.agentId }}</span>
          }
          @if (plan.file) {
            <span class="text-break">{{ plan.file }}</span>
          }
        </div>
        <div class="card-body">
          @if (plan.text) {
            <app-lazy-message-viewer [content]="plan.text" kind="plan" />
          } @else {
            <p class="text-body-secondary mb-0">This call carried no plan text.</p>
          }
        </div>
      </section>
    }
    <app-extract-grid
      rowModel="clientSide"
      height="40vh"
      gridId="session-E11"
      [endpoint]="endpoint()"
      schemaUrl="/extracts/E11/schema"
    />
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PlansTab {
  readonly sessionId = input.required<string>();

  private readonly sessionsApi = inject(SessionsService);

  protected readonly endpoint = computed(
    () => `/sessions/${encodeURIComponent(this.sessionId())}/extracts/E11`,
  );
  protected readonly rows = rxResource({
    params: () => this.sessionId(),
    stream: ({ params }) => this.sessionsApi.getSessionExtract({ id: params, extractId: 'E11' }),
  });
  /** Oldest first: the server's row order is by id, not necessarily by time. */
  protected readonly plans = computed((): Plan[] => {
    if (!this.rows.hasValue()) {
      return [];
    }
    return [...((this.rows.value()!.rows ?? []) as Row[])]
      .sort((a, b) => String(a['ts'] ?? '').localeCompare(String(b['ts'] ?? '')))
      .map((row) => ({
        // A call without plan text shows the archived content of its plan file.
        text: String(row['planText'] ?? row['planFileContent'] ?? ''),
        accepted: row['accepted'] === true,
        time: formatInstant(row['ts']),
        agentId: String(row['agentId'] ?? ''),
        file: String(row['planFile'] ?? ''),
      }));
  });
}
