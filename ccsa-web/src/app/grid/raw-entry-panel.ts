import { HttpClient } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, inject, input, output } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { BASE_PATH } from '../api/variables';
import { LazyMessageViewer } from '../viewer/lazy-message-viewer';

export interface EntryRef {
  readonly sessionId: string;
  readonly entryUuid: string;
}

/** Side panel with the raw JSON of one transcript entry (masked by the server). */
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
      <app-lazy-message-viewer kind="raw-entry" contentFormat="json" [content]="json.value()!" />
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

  private readonly http = inject(HttpClient);
  private readonly basePath = inject(BASE_PATH) as string;

  protected readonly json = rxResource({
    params: () => this.entry(),
    stream: ({ params }) =>
      this.http.get(
        `${this.basePath}/api/v1/sessions/${encodeURIComponent(params.sessionId)}` +
          `/entries/${encodeURIComponent(params.entryUuid)}`,
        { responseType: 'text' },
      ),
  });
}
