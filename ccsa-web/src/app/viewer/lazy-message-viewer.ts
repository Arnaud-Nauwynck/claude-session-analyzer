import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { MessageViewer } from './message-viewer';
import type { ContentKind, Edit } from './tabs';

/**
 * The message viewer as screens use it. `MessageViewer` is referenced only inside `@defer`, so the
 * build puts it, with CodeMirror, marked, highlight.js, yaml and DOMPurify, in chunks loaded when
 * the first viewer is shown. Import only types from the other viewer files, or the split is lost.
 */
@Component({
  selector: 'app-lazy-message-viewer',
  imports: [MessageViewer],
  template: `
    @defer (on immediate) {
      <app-message-viewer
        [content]="content()"
        [kind]="kind()"
        [contentFormat]="contentFormat()"
        [filePath]="filePath()"
        [edits]="edits()"
      />
    } @loading (after 100ms) {
      <p>Loading viewer…</p>
    } @error {
      <p>The viewer could not be loaded.</p>
      <pre>{{ content() }}</pre>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LazyMessageViewer {
  readonly content = input.required<string>();
  readonly kind = input<ContentKind>('text');
  readonly contentFormat = input<string | null>(null);
  readonly filePath = input<string | null>(null);
  readonly edits = input<readonly Edit[] | null>(null);
}
