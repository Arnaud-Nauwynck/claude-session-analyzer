import { HttpClient } from '@angular/common/http';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  input,
  signal,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { BASE_PATH } from '../../api/variables';
import { LazyMessageViewer } from '../../viewer/lazy-message-viewer';

/** The fact digest (E14): Markdown preview, copy, and download as Markdown or JSON. */
@Component({
  selector: 'app-digest-tab',
  imports: [LazyMessageViewer],
  template: `
    <div class="d-flex align-items-center gap-2 mb-2">
      <button
        type="button"
        class="btn btn-sm btn-primary copy"
        [disabled]="!digest.hasValue()"
        (click)="copy()"
      >
        Copy
      </button>
      <button type="button" class="btn btn-sm btn-outline-secondary md" (click)="download('md')">
        Download .md
      </button>
      <button
        type="button"
        class="btn btn-sm btn-outline-secondary json"
        (click)="download('json')"
      >
        Download .json
      </button>
      <span role="status">{{ message() }}</span>
    </div>
    @if (digest.error()) {
      <div class="alert alert-warning" role="alert">The digest could not be loaded.</div>
    } @else if (digest.hasValue()) {
      <app-lazy-message-viewer [content]="digest.value()!" filePath="digest.md" />
    } @else {
      <p role="status">Loading…</p>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DigestTab {
  readonly sessionId = input.required<string>();

  private readonly http = inject(HttpClient);
  private readonly destroyRef = inject(DestroyRef);
  private readonly api = `${inject(BASE_PATH) as string}/api/v1`;
  private readonly url = computed(
    () => `${this.api}/sessions/${encodeURIComponent(this.sessionId())}/digest`,
  );

  protected readonly message = signal('');
  protected readonly digest = rxResource({
    params: () => this.url(),
    stream: ({ params }) =>
      this.http.get(params, { params: { format: 'md' }, responseType: 'text' }),
  });

  protected async copy(): Promise<void> {
    try {
      await navigator.clipboard.writeText(this.digest.value()!);
      this.message.set('Copied.');
    } catch {
      this.message.set('The digest could not be copied.');
    }
  }

  protected download(format: 'md' | 'json'): void {
    this.message.set('');
    this.http
      .get(this.url(), { params: { format }, responseType: 'blob' })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (blob) => {
          const link = document.createElement('a');
          link.href = URL.createObjectURL(blob);
          link.download = `digest-${this.sessionId()}.${format}`;
          link.click();
          // Revoking at once can cancel the download in some browsers.
          setTimeout(() => URL.revokeObjectURL(link.href), 10_000);
        },
        error: () => this.message.set('The digest could not be downloaded.'),
      });
  }
}
