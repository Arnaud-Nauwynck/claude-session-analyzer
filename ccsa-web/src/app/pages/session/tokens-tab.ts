import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { SessionsService } from '../../api/api/sessions.service';
import { ExtractGrid } from '../../grid/extract-grid';
import type { Row } from '../../grid/grid-model';
import { TokensChart } from './tokens-chart';

/**
 * Tokens and context growth per turn of the main agent (chart), and every assistant turn (E02,
 * grid). E02 already carries the context size, so E13 is not needed.
 */
@Component({
  selector: 'app-tokens-tab',
  imports: [ExtractGrid, TokensChart],
  template: `
    @if (turns.error()) {
      <div class="alert alert-warning" role="alert">The token chart could not be loaded.</div>
    } @else if (main().length) {
      <h2 class="h6">Tokens and context per turn (main agent)</h2>
      @defer (on immediate) {
        <app-tokens-chart [turns]="main()" />
      } @loading (after 100ms) {
        <p role="status">Loading chart…</p>
      }
    } @else if (turns.hasValue()) {
      <p class="text-body-secondary empty-state">This session has no assistant turns.</p>
    }
    <app-extract-grid
      rowModel="clientSide"
      height="40vh"
      gridId="session-E02"
      [endpoint]="endpoint()"
      schemaUrl="/extracts/E02/schema"
    />
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TokensTab {
  readonly sessionId = input.required<string>();

  private readonly sessionsApi = inject(SessionsService);

  protected readonly endpoint = computed(
    () => `/sessions/${encodeURIComponent(this.sessionId())}/extracts/E02`,
  );
  protected readonly turns = rxResource({
    params: () => this.sessionId(),
    stream: ({ params }) =>
      this.sessionsApi.getSessionExtract({
        id: params,
        extractId: 'E02',
        includeSubagents: false,
      }),
  });
  /** In turn order: the server's row order is by id, not necessarily by turn. */
  protected readonly main = computed(() =>
    this.turns.hasValue()
      ? [...((this.turns.value()!.rows ?? []) as Row[])].sort(
          (a, b) => Number(a['index']) - Number(b['index']),
        )
      : [],
  );
}
