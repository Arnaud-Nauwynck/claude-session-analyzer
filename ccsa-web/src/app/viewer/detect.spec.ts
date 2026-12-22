import { DetectInput, detectLanguage } from './detect';
import { analyze } from './tabs';

const lang = (content: string, extra: Omit<DetectInput, 'content'> = {}) =>
  detectLanguage({ content, ...extra });

describe('detectLanguage', () => {
  it('detects JSON objects and arrays', () => {
    expect(lang('{"a": [1, 2]}')).toBe('json');
    expect(lang(' [1, 2] ')).toBe('json');
  });

  it('detects YAML mappings and sequences', () => {
    expect(lang('name: ccsa\nmodules:\n  - core\n  - store\n')).toBe('yaml');
    expect(lang('- one\n- two\n')).toBe('yaml');
  });

  it('detects HTML and XML markup', () => {
    expect(lang('<!DOCTYPE html>\n<html><body>x</body></html>')).toBe('html');
    expect(lang('<div class="a"><p>x</p></div>')).toBe('html');
    expect(lang('<?xml version="1.0"?><a/>')).toBe('xml');
    expect(lang('<project><artifactId>x</artifactId></project>')).toBe('xml');
  });

  it('detects diffs', () => {
    expect(lang('--- a/x\n+++ b/x\n@@ -1 +1 @@\n-a\n+b\n')).toBe('diff');
    expect(lang('@@ -1,2 +1,2 @@\n a\n-b\n+c')).toBe('diff');
  });

  it('detects Markdown headings and fences', () => {
    expect(lang('## Plan\n\n- step one\n- step two')).toBe('markdown');
    expect(lang('# Title\n\nSome text.')).toBe('markdown');
    expect(lang('Run this:\n```sh\nls\n```')).toBe('markdown');
  });

  it('takes Java from the file extension or the server format', () => {
    expect(lang('int x;', { filePath: '/src/A.java' })).toBe('java');
    expect(lang('int x;', { contentFormat: 'java' })).toBe('java');
  });

  it('lets the context win over sniffing', () => {
    expect(lang('{"a": 1}', { contentFormat: 'shell' })).toBe('shell');
    expect(lang('# Title\n\ntext', { filePath: 'a.py' })).toBe('python');
  });

  it('does not believe a json format for content that is not JSON', () => {
    expect(lang('## Report\n\nDone.', { contentFormat: 'json' })).toBe('markdown');
  });

  it('guesses a language from the text', () => {
    const java =
      'package demo;\n\nimport java.util.List;\n\npublic class A {\n  @Override\n' +
      '  public String toString() {\n    return "A";\n  }\n}\n';
    expect(lang(java, { contentFormat: 'text' })).toBe('java');
  });

  it('falls back to raw', () => {
    expect(lang('')).toBeNull();
    expect(lang('The build finished without problems.')).toBeNull();
    expect(lang('Error: file not found')).toBeNull();
    expect(lang('42')).toBeNull();
    expect(lang('a.txt:3:hello', { contentFormat: 'grep-prefix' })).toBeNull();
  });
});

describe('analyze', () => {
  const ids = (a: ReturnType<typeof analyze>) => a.tabs.map((t) => t.id);

  it('offers JSON and YAML for JSON content, and opens on JSON', () => {
    const a = analyze({ content: '{"a":1}', kind: 'tool-input' });
    expect(ids(a)).toEqual(['raw', 'json', 'yaml', 'code']);
    expect(a.defaultTab).toBe('json');
    expect(a.json).toBe('{\n  "a": 1\n}');
    expect(a.yaml).toBe('a: 1\n');
  });

  it('opens YAML content on the YAML tab, as is', () => {
    const a = analyze({ content: 'a: 1\nb: 2\n', kind: 'tool-result' });
    expect(a.defaultTab).toBe('yaml');
    expect(a.yaml).toBe('a: 1\nb: 2\n');
  });

  it('opens assistant text, plans, memory and .md files on Markdown', () => {
    for (const kind of ['assistant-text', 'plan', 'memory'] as const) {
      expect(analyze({ content: 'Just a sentence.', kind }).defaultTab).toBe('markdown');
    }
    const read = analyze({ content: 'x', kind: 'tool-result', filePath: '/p/CLAUDE.md' });
    expect(read.defaultTab).toBe('markdown');
  });

  it('offers only Raw for plain text', () => {
    expect(ids(analyze({ content: 'hello', kind: 'tool-result' }))).toEqual(['raw']);
  });

  it('keeps the JSON of a tool input tagged with the language of its file', () => {
    const a = analyze({
      content: '{"file_path":"A.java"}',
      kind: 'tool-input',
      contentFormat: 'java',
      edits: [{ oldString: 'a', newString: 'b' }],
    });
    expect(ids(a)).toEqual(['raw', 'json', 'yaml', 'code', 'diff']);
    expect(a.defaultTab).toBe('diff');
  });

  it('opens HTML on the preview', () => {
    expect(analyze({ content: '<p>x</p>', kind: 'tool-result' }).defaultTab).toBe('html');
  });
});
