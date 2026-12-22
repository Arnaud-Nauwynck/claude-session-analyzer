import { stringify } from 'yaml';
import { DetectInput, detectLanguage, parseJson, parseYamlCollection } from './detect';
import { LANGUAGE_LABELS, LanguageId } from './languages';

/**
 * What the content is in the conversation. It takes part in the choice of the default tab and is
 * the key under which the user's tab choice is remembered.
 */
export type ContentKind =
  | 'prompt'
  | 'assistant-text'
  | 'plan'
  | 'memory'
  | 'tool-input'
  | 'tool-result'
  | 'raw-entry'
  | 'text';

export type TabId = 'raw' | 'json' | 'yaml' | 'code' | 'markdown' | 'html' | 'diff';

/** One replacement of an Edit or MultiEdit call. */
export interface Edit {
  readonly oldString: string;
  readonly newString: string;
}

export interface ViewerInput extends DetectInput {
  readonly kind: ContentKind;
  readonly edits?: readonly Edit[] | null;
}

export interface Tab {
  readonly id: TabId;
  readonly label: string;
}

export interface Analysis {
  readonly language: LanguageId | null;
  /** Applicable tabs, in display order. */
  readonly tabs: readonly Tab[];
  readonly defaultTab: TabId;
  /** Pretty-printed JSON, set when the JSON tab applies. */
  readonly json: string | null;
  /** Set when the YAML tab applies. */
  readonly yaml: string | null;
}

export function analyze(input: ViewerInput): Analysis {
  const { content, kind, filePath, edits } = input;
  const language = detectLanguage(input);

  // A tool input or raw entry is JSON whatever language its content was tagged with.
  const mayBeJson =
    language === null ||
    language === 'json' ||
    language === 'yaml' ||
    kind === 'tool-input' ||
    kind === 'raw-entry';
  const value = mayBeJson ? parseJson(content) : undefined;
  const isJson =
    value !== undefined && (language === 'json' || (typeof value === 'object' && value !== null));
  const json = isJson ? JSON.stringify(value, null, 2) : null;
  let yaml: string | null = null;
  if (isJson) {
    yaml = stringify(value);
  } else if (language === 'yaml' && parseYamlCollection(content) !== undefined) {
    yaml = content;
  }
  const markdown =
    !isJson &&
    (language === 'markdown' ||
      kind === 'assistant-text' ||
      kind === 'plan' ||
      kind === 'memory' ||
      /\.md$/i.test(filePath ?? ''));

  const tabs: Tab[] = [{ id: 'raw', label: 'Raw' }];
  if (json !== null) tabs.push({ id: 'json', label: 'JSON' });
  if (yaml !== null) tabs.push({ id: 'yaml', label: 'YAML' });
  if (language) tabs.push({ id: 'code', label: `Code: ${LANGUAGE_LABELS[language]}` });
  if (markdown) tabs.push({ id: 'markdown', label: 'Markdown' });
  if (language === 'html') tabs.push({ id: 'html', label: 'HTML preview' });
  if (edits?.length) tabs.push({ id: 'diff', label: 'Diff' });

  // Most specific first. A Markdown text is read rendered, not as highlighted source.
  const preference: TabId[] = ['diff', 'markdown', 'html', 'json', 'yaml', 'code', 'raw'];
  // JSON converted to YAML also gives a YAML tab; YAML content itself opens on it.
  if (language === 'yaml' && !isJson) preference.unshift('yaml');
  const defaultTab = preference.find((id) => tabs.some((t) => t.id === id)) ?? 'raw';
  return { language, tabs, defaultTab, json, yaml };
}
