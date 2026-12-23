import { HttpClient } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  input,
  linkedSignal,
  output,
} from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { map } from 'rxjs';
import { BASE_PATH } from '../api/variables';
import { LazyMessageViewer } from '../viewer/lazy-message-viewer';

export interface EntryRef {
  readonly sessionId: string;
  readonly entryUuid: string;
}

/**
 * Side panel with the raw JSON of one transcript entry, masked by the server. On the machine running
 * the server, the secrets can be revealed.
 */
@Component({
  selector: 'app-raw-entry-panel',
  imports: [LazyMessageViewer],
  template: `
    <header>
      <h2>Entry {{ entry().entryUuid }}</h2>
      <button type="button" class="close" (click)="closed.emit()">Close</button>
    </header>
    @if (json.error()) {
      <p role="alert">The entry could not be loaded.</p>
    } @else if (json.hasValue()) {
      @if (revealed()) {
        <div class="alert alert-danger d-flex align-items-center gap-2 py-1" role="status">
          <span class="me-auto">Secrets are shown unmasked.</span>
          <button
            type="button"
            class="reveal btn btn-sm btn-outline-secondary"
            (click)="revealed.set(false)"
          >
            Hide secrets
          </button>
        </div>
      } @else if (masked()) {
        <div class="alert alert-secondary d-flex align-items-center gap-2 py-1">
          <span class="me-auto">Secrets are masked as &lt;REDACTED:kind&gt;.</span>
          @if (json.value()!.revealable) {
            <button
              type="button"
              class="reveal btn btn-sm btn-outline-danger"
              (click)="revealed.set(true)"
            >
              Reveal secrets
            </button>
          } @else {
            <small>Revealing works only on the machine running ccsa.</small>
          }
        </div>
      }
      <app-lazy-message-viewer
        kind="raw-entry"
        contentFormat="json"
        [content]="json.value()!.text"
      />
    } @else {
      <p>Loading…</p>
    }
  `,
  styles: `
    :host {
      position: fixed;
      inset: 0 0 0 auto;
      width: min(40rem, 100%);
      z-index: 10;
      overflow: auto;
      padding: 1rem;
      background: var(--ccsa-surface);
      border-left: 1px solid var(--ccsa-border);
    }
    header {
      display: flex;
      justify-content: space-between;
      align-items: center;
      gap: 1rem;
    }
    h2 {
      font-size: 1rem;
      overflow-wrap: anywhere;
    }
  `,
  host: {
    role: 'complementary',
    'aria-label': 'Raw entry',
    '(keydown.escape)': 'closed.emit()',
  },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class RawEntryPanel {
  readonly entry = input.required<EntryRef>();
  readonly closed = output<void>();

  // Not the generated SessionsService: it parses the entry as JSON, and this shows the text as sent.
  private readonly http = inject(HttpClient);
  private readonly basePath = inject(BASE_PATH) as string;

  /** Asked for by hand, and only for the entry shown: another entry starts masked again. */
  protected readonly revealed = linkedSignal({ source: this.entry, computation: () => false });

  protected readonly json = rxResource({
    params: () => ({ ...this.entry(), reveal: this.revealed() }),
    stream: ({ params }) =>
      this.http
        .get(
          `${this.basePath}/api/v1/sessions/${encodeURIComponent(params.sessionId)}` +
            `/entries/${encodeURIComponent(params.entryUuid)}`,
          {
            responseType: 'text',
            observe: 'response',
            params: params.reveal ? { reveal: true } : {},
          },
        )
        .pipe(
          map((response) => ({
            text: response.body ?? '',
            revealable: response.headers.get('X-Ccsa-Reveal') === 'available',
          })),
        ),
  });
  protected readonly masked = computed(
    () => this.json.hasValue() && this.json.value()!.text.includes('<REDACTED:'),
  );
}
