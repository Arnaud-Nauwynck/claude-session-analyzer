import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { HistoryService } from '../../api/api/history.service';
import { formatInstant } from '../../grid/col-defs';

const LIMIT = 200;

/**
 * The prompts of `history.jsonl`, newest first: all of them, or those containing the words as typed.
 * Unlike the search of the sessions (E16), this is not by whole words.
 */
@Component({
  selector: 'app-prompt-history',
  imports: [RouterLink],
  template: `
    @if (error()) {
      <div class="alert alert-warning py-1" role="alert">{{ error() }}</div>
    } @else if (prompts.hasValue()) {
      @if (prompts.value().length === 0) {
        <p class="text-body-secondary empty-state" role="status">No prompt in the history.</p>
      } @else {
        @if (prompts.value().length === limit) {
          <p class="small text-body-secondary">Only the newest {{ limit }} prompts are shown.</p>
        }
        <table class="table table-sm">
          <thead>
            <tr>
              <th scope="col">Time (UTC)</th>
              <th scope="col">Prompt</th>
              <th scope="col">Project</th>
              <th scope="col">Session</th>
            </tr>
          </thead>
          <tbody>
            @for (prompt of prompts.value(); track $index) {
              <tr>
                <td class="text-nowrap">{{ time(prompt.ts) }}</td>
                <td class="text-break">{{ prompt.text }}</td>
                <td class="text-break">{{ prompt.project }}</td>
                <td class="text-break">
                  @if (prompt.sessionId) {
                    <a [routerLink]="['/sessions', prompt.sessionId]">{{ prompt.sessionId }}</a>
                  }
                </td>
              </tr>
            }
          </tbody>
        </table>
      }
    } @else {
      <p class="text-body-secondary" role="status">Loading…</p>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PromptHistory {
  /** What the prompts have to contain; empty for all. */
  readonly q = input('');
  /** Changed to read the same words again. */
  readonly run = input(0);

  private readonly historyApi = inject(HistoryService);

  protected readonly limit = LIMIT;
  protected readonly prompts = rxResource({
    params: () => ({ q: this.q(), run: this.run() }),
    stream: ({ params }) =>
      this.historyApi.getPromptHistory({ q: params.q || undefined, limit: LIMIT }),
  });
  protected readonly error = computed(() => {
    const error = this.prompts.error();
    if (!error) {
      return '';
    }
    return `The prompt history cannot be read (${(error as Partial<HttpErrorResponse>).status}).`;
  });

  protected time(ts: string | undefined): string {
    return ts ? formatInstant(ts) : '';
  }
}
