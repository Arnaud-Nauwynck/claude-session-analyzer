import type { TimelineItem } from '../../api/model/timeline-item';
import type { ContentKind, Edit } from '../../viewer/tabs';

/** One timeline item, prepared for its list row and for the message viewer. */
export interface TimelineRow {
  readonly index: number;
  readonly item: TimelineItem;
  readonly label: string;
  readonly badge: string;
  readonly preview: string;
  readonly content: string;
  readonly kind: ContentKind;
  readonly contentFormat: string | null;
  readonly filePath: string | null;
  readonly edits: readonly Edit[] | null;
}

const LABELS: Readonly<Record<string, [string, string, ContentKind]>> = {
  prompt: ['Prompt', 'text-bg-primary', 'prompt'],
  assistant_text: ['Assistant', 'text-bg-success', 'assistant-text'],
  tool_call: ['Tool', 'text-bg-secondary', 'tool-input'],
};

export function timelineRow(item: TimelineItem, index: number): TimelineRow {
  const [label, badge, kind] = LABELS[item.kind ?? ''] ?? LABELS['tool_call'];
  const isTool = kind === 'tool-input';
  const content = (isTool ? item.input : item.text) ?? '';
  const input = isTool ? objectOf(content) : {};
  const path = typeof input['file_path'] === 'string' ? input['file_path'] : null;
  const summary = [input['command'], path, input['pattern'], input['description']].find(
    (v): v is string => typeof v === 'string',
  );
  return {
    index,
    item,
    label: isTool ? (item.tool ?? label) : label,
    badge,
    preview: (summary ?? content).slice(0, 200).replace(/\s+/g, ' '),
    content,
    kind,
    contentFormat: isTool ? 'json' : null,
    filePath: path,
    edits: isTool ? editsOf(input) : null,
  };
}

export function objectOf(json: string): Record<string, unknown> {
  try {
    const value: unknown = JSON.parse(json);
    return value && typeof value === 'object' ? (value as Record<string, unknown>) : {};
  } catch {
    return {};
  }
}

/** The replacements of an Edit or MultiEdit input, for the Diff tab. */
export function editsOf(input: Record<string, unknown>): Edit[] | null {
  const list = Array.isArray(input['edits']) ? input['edits'] : [input];
  const edits = list.flatMap((e) => {
    const { old_string: oldString, new_string: newString } = (e ?? {}) as Record<string, unknown>;
    return typeof oldString === 'string' && typeof newString === 'string'
      ? [{ oldString, newString }]
      : [];
  });
  return edits.length ? edits : null;
}
