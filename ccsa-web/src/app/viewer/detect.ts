import hljs from 'highlight.js/lib/core';
import bash from 'highlight.js/lib/languages/bash';
import java from 'highlight.js/lib/languages/java';
import javascript from 'highlight.js/lib/languages/javascript';
import json from 'highlight.js/lib/languages/json';
import markdown from 'highlight.js/lib/languages/markdown';
import python from 'highlight.js/lib/languages/python';
import sql from 'highlight.js/lib/languages/sql';
import typescript from 'highlight.js/lib/languages/typescript';
import xml from 'highlight.js/lib/languages/xml';
import yaml from 'highlight.js/lib/languages/yaml';
import { isMap, isSeq, parseDocument } from 'yaml';
import { LanguageId, isLanguageId, languageOfPath } from './languages';

/** Minimum `highlightAuto` relevance below which the content stays Raw. */
export const MIN_RELEVANCE = 8;

/** Sniffing and guessing look at no more than this much text. */
const SNIFF_LIMIT = 100_000;

/** `highlightAuto` is slow on long texts, and the start of a text is enough to guess. */
const GUESS_LIMIT = 10_000;

const GUESSABLE = {
  java,
  python,
  javascript,
  typescript,
  shell: bash,
  sql,
  json,
  yaml,
  xml,
  markdown,
};
for (const [name, language] of Object.entries(GUESSABLE)) {
  hljs.registerLanguage(name, language);
}

export interface DetectInput {
  readonly content: string;
  /** `content_format` computed by the server at ingest. */
  readonly contentFormat?: string | null;
  /** File the content was read from or written to. */
  readonly filePath?: string | null;
}

/**
 * Language of a content, or null when it is plain text. The first answer wins: server format (then
 * the file extension, which is what the server derives it from), structural sniffing, and last a
 * statistical guess.
 */
export function detectLanguage(input: DetectInput): LanguageId | null {
  return fromContext(input) ?? sniff(input.content) ?? guess(input.content);
}

function fromContext({ content, contentFormat, filePath }: DetectInput): LanguageId | null {
  // `text` (unknown extension) and `grep-prefix` name no language. `json` is the server's default
  // for any other tool, whose result may well be prose, so it has to parse.
  if (
    contentFormat &&
    isLanguageId(contentFormat) &&
    (contentFormat !== 'json' || parseJson(content) !== undefined)
  ) {
    return contentFormat;
  }
  return languageOfPath(filePath);
}

/** The parsed value, or undefined when the text is not JSON. */
export function parseJson(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}

/** The value of a YAML mapping or sequence, or undefined for anything else. */
export function parseYamlCollection(text: string): unknown {
  try {
    const doc = parseDocument(text);
    if (doc.errors.length > 0 || !(isMap(doc.contents) || isSeq(doc.contents))) {
      return undefined;
    }
    return doc.toJS() as unknown;
  } catch {
    return undefined; // e.g. too many aliases, or nesting too deep
  }
}

function sniff(content: string): LanguageId | null {
  const text = content.trim();
  if (!text) {
    return null;
  }
  // A bare number or string is valid JSON but says nothing about the format.
  const value = parseJson(text);
  if (typeof value === 'object' && value !== null) {
    return 'json';
  }
  const head = text.slice(0, SNIFF_LIMIT);
  // Diffs and Markdown often parse as YAML too (lists, `key: value` lines), so their unambiguous
  // marks are looked for first.
  if (looksLikeDiff(head)) {
    return 'diff';
  }
  if (head.startsWith('<')) {
    return sniffMarkup(head);
  }
  if (looksLikeMarkdown(head)) {
    return 'markdown';
  }
  return looksLikeYaml(text) ? 'yaml' : null;
}

function looksLikeDiff(text: string): boolean {
  return /^@@ -\d+(,\d+)? \+\d+(,\d+)? @@/m.test(text) || /^--- .*\n\+\+\+ /m.test(text);
}

function sniffMarkup(text: string): LanguageId | null {
  if (text.startsWith('<?xml')) {
    return 'xml';
  }
  if (/^<(!doctype html|html|head|body)\b/i.test(text)) {
    return 'html';
  }
  const open = /^(?:<!--[\s\S]*?-->\s*)*<([A-Za-z][\w:.-]*)(\s[^<>]*)?>/.exec(text);
  if (!open) {
    return null;
  }
  const [tag, name] = open;
  const isVoid = /^(br|hr|img|input|meta|link)$/i.test(name);
  if (!(isVoid || tag.endsWith('/>') || text.includes(`</${name}>`))) {
    return null;
  }
  const unknown = /[:.]/.test(name) || document.createElement(name) instanceof HTMLUnknownElement;
  return unknown ? 'xml' : 'html';
}

/** A code fence, a sub-heading, or a title followed by a blank line. */
function looksLikeMarkdown(text: string): boolean {
  if (/^ {0,3}(```|~~~)/m.test(text) || /^#{2,6} \S/m.test(text)) {
    return true;
  }
  // A single `#` line is also a comment in shell, Python and YAML.
  return /^# \S.*\n[ \t]*\n/.test(text) || /^# [^\n]+$/.test(text);
}

function looksLikeYaml(text: string): boolean {
  // One `word: rest` line is ordinary prose ("Error: file not found").
  if (!text.includes('\n') || text.length > SNIFF_LIMIT) {
    return false;
  }
  return parseYamlCollection(text) !== undefined;
}

function guess(content: string): LanguageId | null {
  const text = content.slice(0, GUESS_LIMIT);
  if (!text.trim()) {
    return null;
  }
  const result = hljs.highlightAuto(text, Object.keys(GUESSABLE));
  return result.language && result.relevance >= MIN_RELEVANCE && isLanguageId(result.language)
    ? result.language
    : null;
}
