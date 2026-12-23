import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  inject,
  input,
  signal,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { SessionsService } from '../../api/api/sessions.service';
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

  private readonly sessionsApi = inject(SessionsService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly message = signal('');
  protected readonly digest = rxResource({
    params: () => this.sessionId(),
    stream: ({ params }) => this.sessionsApi.getSessionDigest({ id: params, format: 'md' }),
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
    this.sessionsApi
      .getSessionDigest({ id: this.sessionId(), format })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (text) => {
          const blob = new Blob([text], {
            type: format === 'md' ? 'text/markdown' : 'application/json',
          });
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
