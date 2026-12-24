import { defaultKeymap } from '@codemirror/commands';
import { html } from '@codemirror/lang-html';
import { java } from '@codemirror/lang-java';
import { javascript } from '@codemirror/lang-javascript';
import { json } from '@codemirror/lang-json';
import { markdown } from '@codemirror/lang-markdown';
import { python } from '@codemirror/lang-python';
import { sql } from '@codemirror/lang-sql';
import { xml } from '@codemirror/lang-xml';
import { yaml } from '@codemirror/lang-yaml';
import {
  LanguageSupport,
  StreamLanguage,
  codeFolding,
  foldGutter,
  foldKeymap,
  syntaxHighlighting,
} from '@codemirror/language';
import { c, cpp, kotlin } from '@codemirror/legacy-modes/mode/clike';
import { css } from '@codemirror/legacy-modes/mode/css';
import { diff } from '@codemirror/legacy-modes/mode/diff';
import { go } from '@codemirror/legacy-modes/mode/go';
import { groovy } from '@codemirror/legacy-modes/mode/groovy';
import { rust } from '@codemirror/legacy-modes/mode/rust';
import { shell } from '@codemirror/legacy-modes/mode/shell';
import { toml } from '@codemirror/legacy-modes/mode/toml';
import { MergeView, unifiedMergeView } from '@codemirror/merge';
import { highlightSelectionMatches, search, searchKeymap } from '@codemirror/search';
import { EditorState, Extension } from '@codemirror/state';
import { EditorView, keymap, lineNumbers } from '@codemirror/view';
import { classHighlighter } from '@lezer/highlight';
import { LanguageId } from './languages';

const SUPPORT: Record<LanguageId, () => LanguageSupport | StreamLanguage<unknown>> = {
  java: () => java(),
  kotlin: () => StreamLanguage.define(kotlin),
  groovy: () => StreamLanguage.define(groovy),
  python: () => python(),
  javascript: () => javascript(),
  jsx: () => javascript({ jsx: true }),
  typescript: () => javascript({ typescript: true }),
  tsx: () => javascript({ typescript: true, jsx: true }),
  go: () => StreamLanguage.define(go),
  rust: () => StreamLanguage.define(rust),
  c: () => StreamLanguage.define(c),
  cpp: () => StreamLanguage.define(cpp),
  markdown: () => markdown(),
  json: () => json(),
  yaml: () => yaml(),
  toml: () => StreamLanguage.define(toml),
  xml: () => xml(),
  html: () => html(),
  css: () => StreamLanguage.define(css),
  sql: () => sql(),
  shell: () => StreamLanguage.define(shell),
  diff: () => StreamLanguage.define(diff),
};

export function parserFor(language: LanguageId) {
  const support = SUPPORT[language]();
  return support instanceof LanguageSupport ? support.language.parser : support.parser;
}

/**
 * Chrome of the views in the theme's colours. It has to be a CodeMirror theme: the editor's
 * built-in light theme is more specific than the rules of `message-viewer.css`.
 */
const THEME = EditorView.theme({
  '.cm-gutters': {
    backgroundColor: 'var(--ccsa-surface)',
    color: 'var(--ccsa-muted)',
    borderColor: 'var(--ccsa-border)',
  },
  '.cm-panels': {
    backgroundColor: 'var(--ccsa-surface)',
    color: 'var(--ccsa-foreground)',
  },
  '.cm-panels-top': { borderBottomColor: 'var(--ccsa-border)' },
  '.cm-button, .cm-button:active': {
    backgroundColor: 'var(--ccsa-background)',
    backgroundImage: 'none',
    borderColor: 'var(--ccsa-border)',
  },
  '.cm-textfield': {
    backgroundColor: 'var(--ccsa-background)',
    borderColor: 'var(--ccsa-border)',
  },
  '.cm-foldPlaceholder': {
    backgroundColor: 'var(--ccsa-surface)',
    color: 'var(--ccsa-muted)',
    borderColor: 'var(--ccsa-border)',
  },
});

/** Read-only view setup. Token colours come from the `tok-*` classes, styled with the theme. */
function readOnly(language: LanguageId | null): Extension[] {
  return [
    lineNumbers(),
    codeFolding(),
    foldGutter(),
    EditorState.readOnly.of(true),
    // Not editable, but still focusable so that the search and copy shortcuts work.
    EditorView.editable.of(false),
    EditorView.contentAttributes.of({ tabindex: '0', 'aria-label': 'Content' }),
    EditorView.lineWrapping,
    THEME,
    search({ top: true }),
    highlightSelectionMatches(),
    syntaxHighlighting(classHighlighter),
    keymap.of([...searchKeymap, ...foldKeymap, ...defaultKeymap]),
    language ? SUPPORT[language]() : [],
  ];
}

export function createView(
  parent: HTMLElement,
  text: string,
  language: LanguageId | null,
): EditorView {
  return new EditorView({ parent, doc: text, extensions: readOnly(language) });
}

/** Diff of one replacement, with the views to search in. */
export function createDiff(
  parent: HTMLElement,
  oldText: string,
  newText: string,
  language: LanguageId | null,
  sideBySide: boolean,
): { views: EditorView[]; destroy(): void } {
  if (sideBySide) {
    const merge = new MergeView({
      parent,
      a: { doc: oldText, extensions: readOnly(language) },
      b: { doc: newText, extensions: readOnly(language) },
    });
    return { views: [merge.a, merge.b], destroy: () => merge.destroy() };
  }
  const view = new EditorView({
    parent,
    doc: newText,
    extensions: [readOnly(language), unifiedMergeView({ original: oldText, mergeControls: false })],
  });
  return { views: [view], destroy: () => view.destroy() };
}
