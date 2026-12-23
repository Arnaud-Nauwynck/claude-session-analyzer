import { classHighlighter, highlightTree } from '@lezer/highlight';
import DOMPurify from 'dompurify';
import { Marked } from 'marked';
import { parserFor } from './codemirror';
import { isLanguageId, languageOfPath } from './languages';

export interface Heading {
  readonly id: string;
  readonly level: number;
  readonly text: string;
}

export interface RenderedMarkdown {
  /** Sanitized HTML. */
  readonly html: string;
  readonly headings: readonly Heading[];
}

/** The server's mask of a secret. Unescaped, it would parse as a link or as an unknown tag. */
const REDACTION_MARKER = /<(REDACTED:[\w.-]+)>/g;

const marked = new Marked({
  gfm: true,
  extensions: [
    {
      name: 'redaction',
      level: 'inline',
      start: (src: string) => src.indexOf('<REDACTED:'),
      tokenizer(src: string) {
        const match = /^<(REDACTED:[\w.-]+)>/.exec(src);
        return match ? { type: 'redaction', raw: match[0], kind: match[1] } : undefined;
      },
      renderer: (token) => `&lt;${token['kind'] as string}&gt;`,
    },
  ],
});

/** Attributes that make the browser fetch something as soon as the content is shown. */
const LOADING_ATTRIBUTES = new Set(['src', 'srcset', 'poster', 'background', 'xlink:href']);

/**
 * Sanitizes HTML coming from a transcript. Besides scripts, it removes styles, forms and remote
 * resources: showing a message must neither restyle the app nor send a request anywhere.
 *
 * @param inertLinks drop link targets, for content that must not navigate at all
 */
export function sanitize(html: string, inertLinks = false): string {
  const purify = DOMPurify(window);
  purify.addHook('uponSanitizeAttribute', (node, data) => {
    const isLink = node.nodeName.toLowerCase() === 'a';
    const loads = LOADING_ATTRIBUTES.has(data.attrName) || (data.attrName === 'href' && !isLink);
    if (loads && !/^(data:|#)/.test(data.attrValue)) {
      data.keepAttr = false;
    }
    if (inertLinks && isLink && data.attrName.endsWith('href')) {
      data.keepAttr = false;
    }
  });
  purify.addHook('afterSanitizeAttributes', (node) => {
    if (node.nodeName.toLowerCase() === 'a' && node.hasAttribute('href')) {
      node.setAttribute('target', '_blank');
      node.setAttribute('rel', 'noopener noreferrer');
    }
  });
  return purify.sanitize(html.replace(REDACTION_MARKER, '&lt;$1&gt;'), {
    FORBID_TAGS: ['style', 'form', 'link', 'meta', 'base'],
    FORBID_ATTR: ['style'],
  });
}

/** GitHub-flavoured Markdown to sanitized HTML, with highlighted fences and a heading list. */
export function renderMarkdown(source: string): RenderedMarkdown {
  const template = document.createElement('template');
  template.innerHTML = sanitize(marked.parse(source, { async: false }));
  const headings: Heading[] = [];
  template.content.querySelectorAll('h1, h2, h3, h4, h5, h6').forEach((h, i) => {
    h.id = `md-heading-${i}`;
    headings.push({ id: h.id, level: Number(h.tagName[1]), text: h.textContent ?? '' });
  });
  template.content.querySelectorAll('pre > code[class*="language-"]').forEach(highlightFence);
  return { html: template.innerHTML, headings };
}

/** Highlights a fenced block with the parser the code views use for the same language. */
function highlightFence(code: Element): void {
  const name = /language-([\w+#-]+)/.exec(code.className)?.[1]?.toLowerCase() ?? '';
  const language = isLanguageId(name) ? name : languageOfPath(`fence.${name}`);
  if (!language) {
    return;
  }
  const text = code.textContent ?? '';
  const nodes: (Node | string)[] = [];
  let done = 0;
  highlightTree(parserFor(language).parse(text), classHighlighter, (from, to, classes) => {
    const span = document.createElement('span');
    span.className = classes;
    span.textContent = text.slice(from, to);
    nodes.push(text.slice(done, from), span);
    done = to;
  });
  nodes.push(text.slice(done));
  code.replaceChildren(...nodes);
}
