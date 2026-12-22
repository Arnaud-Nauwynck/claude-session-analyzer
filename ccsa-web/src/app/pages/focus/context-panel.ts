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
import { RouterLink } from '@angular/router';
import type { Context } from '../../api/model/context';
import { BASE_PATH } from '../../api/variables';
import { formatInstant } from '../../grid/col-defs';
import { RawEntryPanel } from '../../grid/raw-entry-panel';
import { LazyMessageViewer } from '../../viewer/lazy-message-viewer';
import { editsOf, objectOf } from '../session/timeline-row';

export interface CallRef {
  readonly sessionId: string;
  readonly toolUseId: string;
}

/** What surrounds one call of the message grid: prompt, assistant text, input and result head. */
@Component({
  selector: 'app-context-panel',
  imports: [LazyMessageViewer, RawEntryPanel, RouterLink],
  templateUrl: './context-panel.html',
  host: {
    class: 'd-block card card-body',
    role: 'complementary',
    'aria-label': 'Message context',
    '(keydown.escape)': 'closed.emit()',
  },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ContextPanel {
  readonly pathId = input.required<string>();
  readonly call = input.required<CallRef>();
  readonly closed = output<void>();

  private readonly http = inject(HttpClient);
  private readonly api = `${inject(BASE_PATH) as string}/api/v1`;

  protected readonly context = rxResource({
    params: () => ({ pathId: this.pathId(), call: this.call() }),
    stream: ({ params }) =>
      this.http.get<Context>(
        `${this.api}/files/${encodeURIComponent(params.pathId)}` +
          `/messages/${encodeURIComponent(params.call.toolUseId)}/context`,
        { params: { sessionId: params.call.sessionId } },
      ),
  });
  protected readonly value = computed(() =>
    this.context.hasValue() ? this.context.value()! : null,
  );
  protected readonly input = computed(() => {
    const input = objectOf(this.value()?.input ?? '');
    const path = input['file_path'];
    return { filePath: typeof path === 'string' ? path : null, edits: editsOf(input) };
  });
  /** Whether the raw entry is shown over the page; another call closes it. */
  protected readonly raw = linkedSignal({ source: this.call, computation: () => false });
  protected readonly time = formatInstant;
}
