import { ComponentFixture, TestBed } from '@angular/core/testing';
import { findNext } from './find-text';
import { renderMarkdown, sanitize } from './markdown';
import { MessageViewer } from './message-viewer';
import { TAB_STORAGE_PREFIX } from './tab-preference';

async function create(
  inputs: Record<string, unknown>,
): Promise<ComponentFixture<MessageViewer>> {
  const fixture = TestBed.createComponent(MessageViewer);
  for (const [name, value] of Object.entries(inputs)) {
    fixture.componentRef.setInput(name, value);
  }
  await fixture.whenStable();
  return fixture;
}

const element = (f: ComponentFixture<unknown>) => f.nativeElement as HTMLElement;

const selected = (f: ComponentFixture<unknown>) =>
  element(f).querySelector('[aria-selected="true"]')?.getAttribute('data-tab');

async function click(f: ComponentFixture<unknown>, selector: string): Promise<void> {
  element(f).querySelector<HTMLButtonElement>(selector)!.click();
  await f.whenStable();
}

describe('MessageViewer', () => {
  beforeEach(() => localStorage.clear());

  it('keeps redaction markers visible in Markdown and HTML', () => {
    const marker = '<REDACTED:token>';
    for (const source of [
      `key ${marker} here`,
      `${marker}\n`,
      `\`${marker}\``,
      `\`\`\`\n${marker}\n\`\`\``,
      `<div>${marker}</div>`,
    ]) {
      const host = document.createElement('div');
      host.innerHTML = renderMarkdown(source).html;
      expect(host.textContent).toContain(marker);
    }
    const page = document.createElement('div');
    page.innerHTML = sanitize(`<p>${marker}</p>`, true);
    expect(page.textContent).toBe(marker);
  });

  it('shows the detected tab and remembers the choice per content kind', async () => {
    const first = await create({ content: '{"a":1}', kind: 'tool-result' });
    expect(selected(first)).toBe('json');
    expect(element(first).querySelector('.cm-content')?.textContent).toContain('"a": 1');

    await click(first, '[data-tab="raw"]');
    expect(element(first).querySelector('.cm-content')?.textContent).toBe('{"a":1}');
    expect(localStorage.getItem(TAB_STORAGE_PREFIX + 'tool-result')).toBe('raw');

    expect(selected(await create({ content: '{"b":2}', kind: 'tool-result' }))).toBe('raw');
    expect(selected(await create({ content: '{"b":2}', kind: 'tool-input' }))).toBe('json');
  });

  it('ignores a remembered tab that does not apply', async () => {
    localStorage.setItem(TAB_STORAGE_PREFIX + 'text', 'json');
    expect(selected(await create({ content: 'plain' }))).toBe('raw');
  });

  it('copies what the tab shows', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    const fixture = await create({ content: '{"a":1}' });
    await click(fixture, '.mv-copy');
    expect(writeText).toHaveBeenCalledWith('{\n  "a": 1\n}');
    expect(element(fixture).querySelector('.mv-copy')?.textContent?.trim()).toBe('Copied');
  });

  it('opens the search panel of a code view', async () => {
    const fixture = await create({ content: 'plain' });
    await click(fixture, '.mv-search');
    expect(element(fixture).querySelector('.cm-search')).not.toBeNull();
  });

  it('shows an edit as a unified or side-by-side diff', async () => {
    const fixture = await create({
      content: '{}',
      kind: 'tool-input',
      edits: [{ oldString: 'old line', newString: 'new line' }],
    });
    expect(selected(fixture)).toBe('diff');
    expect(element(fixture).querySelector('.cm-deletedChunk')?.textContent).toContain('old line');

    await click(fixture, '.mv-split');
    expect(element(fixture).querySelector('.cm-mergeView')).not.toBeNull();
  });

  it('renders Markdown with an outline, and its source on demand', async () => {
    const fixture = await create({
      content: '# A\n\n## B\n\n## C\n\n## D\n\n- [x] done',
      kind: 'assistant-text',
    });
    expect(element(fixture).querySelectorAll('.mv-outline button')).toHaveLength(4);
    expect(element(fixture).querySelector('.mv-markdown input[type="checkbox"]')).not.toBeNull();

    await click(fixture, '.mv-source');
    expect(element(fixture).querySelector('.cm-content')?.textContent).toContain('## B');
  });

  it('previews HTML in a sandbox that runs no script', async () => {
    const fixture = await create({
      content:
        '<div onclick="alert(1)"><a href="https://example.com/">go</a>' +
        '<img src="https://example.com/x.png"><script>alert(2)</script></div>',
    });
    expect(selected(fixture)).toBe('html');
    const frame = element(fixture).querySelector('iframe')!;
    expect(frame.hasAttribute('sandbox')).toBe(true);
    expect(frame.getAttribute('sandbox')).not.toContain('allow-scripts');
    const document = frame.getAttribute('srcdoc')!;
    expect(document).toContain("default-src 'none'");
    expect(document).toContain('>go</a>');
    expect(document).not.toMatch(/alert|<script|https:\/\/example/);
  });
});

describe('renderMarkdown', () => {
  it('removes scripts, handlers, script URLs, styles and remote resources (XSS)', () => {
    const { html } = renderMarkdown(
      [
        '<script>alert(1)</script>',
        '<img src="x" onerror="alert(2)">',
        '[click](javascript:alert(3))',
        '<iframe src="https://evil.example/"></iframe>',
        '<svg><image href="https://evil.example/i" onload="alert(4)"/></svg>',
        '<style>body{display:none}</style>',
        '<form action="https://evil.example/"><button>send</button></form>',
        '![pixel](https://evil.example/p.gif)',
        '<div style="background:url(https://evil.example/b)">d</div>',
      ].join('\n\n'),
    );
    expect(html).not.toMatch(/<script|onerror|onload|javascript:|<iframe|<style|<form|style=/i);
    expect(html).not.toContain('evil.example');
  });

  it('keeps links, opening in a new tab', () => {
    const { html } = renderMarkdown('[docs](https://example.com/)');
    expect(html).toContain('href="https://example.com/"');
    expect(html).toContain('rel="noopener noreferrer"');
  });

  it('renders tables and highlights fenced code', () => {
    const { html } = renderMarkdown('|a|\n|-|\n|1|\n\n```java\nclass A {}\n```');
    expect(html).toContain('<table>');
    expect(html).toContain('<span class="tok-keyword">class</span>');
  });
});

describe('findNext', () => {
  it('selects occurrences in turn, across elements, and wraps around', () => {
    const root = document.createElement('div');
    root.innerHTML = '<p>Alpha <b>be</b>ta</p><p>beta</p>';
    document.body.append(root);
    const selection = document.getSelection()!;
    const found = () => [selection.toString(), selection.anchorNode?.textContent];

    expect(findNext(root, 'BETA')).toBe(true);
    expect(found()).toEqual(['beta', 'be']);
    findNext(root, 'beta');
    expect(found()).toEqual(['beta', 'beta']);
    findNext(root, 'beta');
    expect(found()).toEqual(['beta', 'be']);
    expect(findNext(root, 'gamma')).toBe(false);
    root.remove();
  });
});
