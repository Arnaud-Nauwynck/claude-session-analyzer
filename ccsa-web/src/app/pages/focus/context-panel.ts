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
import type { Observable } from 'rxjs';
import { FilesService } from '../../api/api/files.service';
import { formatInstant } from '../../grid/col-defs';
import { RawEntryPanel } from '../../grid/raw-entry-panel';
import { LazyMessageViewer } from '../../viewer/lazy-message-viewer';
import { editsOf, objectOf } from '../session/timeline-row';

/** The body of `GET /files/{pathId}/history`. */
interface FileHistory {
  readonly versions: readonly {
    readonly version: number;
    readonly backupTime: string | null;
    readonly existed: boolean;
    readonly content: string | null;
  }[];
  readonly current: string | null;
}

const WRITING_TOOLS = ['Edit', 'MultiEdit', 'Write', 'NotebookEdit'];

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

  private readonly filesApi = inject(FilesService);

  protected readonly context = rxResource({
    params: () => ({ pathId: this.pathId(), call: this.call() }),
    stream: ({ params }) =>
      this.filesApi.getFileMessageContext({
        pathId: Number(params.pathId),
        toolUseId: params.call.toolUseId,
        sessionId: params.call.sessionId,
      }),
  });
  protected readonly value = computed(() =>
    this.context.hasValue() ? this.context.value()! : null,
  );
  protected readonly input = computed(() => {
    const input = objectOf(this.value()?.input ?? '');
    const path = input['file_path'];
    return { filePath: typeof path === 'string' ? path : null, edits: editsOf(input) };
  });
  private readonly history = rxResource({
    params: () => {
      const c = this.value();
      return c?.sessionId && WRITING_TOOLS.includes(c.tool ?? '')
        ? { pathId: this.pathId(), session: c.sessionId }
        : undefined;
    },
    stream: ({ params }) =>
      this.filesApi.getFileHistory({
        pathId: Number(params.pathId),
        session: params.session,
      }) as Observable<FileHistory>,
  });
  protected readonly historyFailed = computed(() => !!this.history.error());
  /**
   * The file as backed up last before the call, against the next backup, or else the file as it is
   * now. Null without a backup; `edits` is null when one of the two sides cannot be shown.
   */
  protected readonly change = computed(() => {
    if (!this.history.hasValue()) {
      return null;
    }
    const { versions, current } = this.history.value()!;
    if (!versions.length) {
      return null;
    }
    const called = Date.parse(this.value()?.ts ?? '');
    let index = 0;
    versions.forEach((v, i) => {
      if (Date.parse(v.backupTime ?? '') <= called) {
        index = i;
      }
    });
    const before = versions[index];
    const after = versions.at(index + 1);
    const text = (v: FileHistory['versions'][number]) => (v.existed ? v.content : '');
    const oldString = text(before);
    const newString = after ? text(after) : current;
    return {
      from: `backup v${before.version}`,
      to: after ? `backup v${after.version}` : 'the current file',
      content: newString ?? '',
      edits: oldString === null || newString === null ? null : [{ oldString, newString }],
    };
  });
  /** Whether the raw entry is shown over the page; another call closes it. */
  protected readonly raw = linkedSignal({ source: this.call, computation: () => false });
  protected readonly time = formatInstant;
}
