/**
 * Language ids used by the viewer. They match the `content_format` values the server assigns at
 * ingest (ccsa-core `ToolCallExtractor`), so a server value can be used as is.
 */
export const LANGUAGE_LABELS = {
  java: 'Java',
  kotlin: 'Kotlin',
  groovy: 'Groovy',
  python: 'Python',
  javascript: 'JavaScript',
  jsx: 'JSX',
  typescript: 'TypeScript',
  tsx: 'TSX',
  go: 'Go',
  rust: 'Rust',
  c: 'C',
  cpp: 'C++',
  markdown: 'Markdown',
  json: 'JSON',
  yaml: 'YAML',
  toml: 'TOML',
  xml: 'XML',
  html: 'HTML',
  css: 'CSS',
  sql: 'SQL',
  shell: 'Shell',
  diff: 'Diff',
} as const;

export type LanguageId = keyof typeof LANGUAGE_LABELS;

/** Same mapping as `LANGUAGE_BY_EXTENSION` of the server, plus a few obvious extensions. */
const BY_EXTENSION: Readonly<Record<string, LanguageId>> = {
  java: 'java',
  kt: 'kotlin',
  groovy: 'groovy',
  gradle: 'groovy',
  py: 'python',
  js: 'javascript',
  mjs: 'javascript',
  cjs: 'javascript',
  jsx: 'jsx',
  ts: 'typescript',
  tsx: 'tsx',
  go: 'go',
  rs: 'rust',
  c: 'c',
  h: 'c',
  cpp: 'cpp',
  cc: 'cpp',
  hpp: 'cpp',
  md: 'markdown',
  json: 'json',
  yml: 'yaml',
  yaml: 'yaml',
  toml: 'toml',
  xml: 'xml',
  html: 'html',
  htm: 'html',
  css: 'css',
  sql: 'sql',
  sh: 'shell',
  bash: 'shell',
  diff: 'diff',
  patch: 'diff',
};

export function languageOfPath(path: string | null | undefined): LanguageId | null {
  const name = path?.slice(path.lastIndexOf('/') + 1) ?? '';
  const dot = name.lastIndexOf('.');
  const extension = name.slice(dot + 1).toLowerCase();
  return dot >= 0 && Object.hasOwn(BY_EXTENSION, extension) ? BY_EXTENSION[extension] : null;
}

export function isLanguageId(value: string): value is LanguageId {
  return Object.hasOwn(LANGUAGE_LABELS, value);
}
