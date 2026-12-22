import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  ViewEncapsulation,
  afterRenderEffect,
  computed,
  inject,
  input,
  linkedSignal,
  signal,
  viewChild,
} from '@angular/core';
import { DomSanitizer } from '@angular/platform-browser';
import { openSearchPanel } from '@codemirror/search';
import type { EditorView } from '@codemirror/view';
import { createDiff, createView } from './codemirror';
import { findNext } from './find-text';
import { LanguageId, languageOfPath } from './languages';
import { renderMarkdown, sanitize } from './markdown';
import { readTab, storeTab } from './tab-preference';
import { ContentKind, Edit, TabId, analyze } from './tabs';

/** Rendered Markdown gets a heading outline from this many headings on. */
const OUTLINE_MIN_HEADINGS = 4;

/** Keeps remote resources out of the preview even if the sanitizer lets one through. */
const PREVIEW_POLICY =
  '<meta http-equiv="Content-Security-Policy" content="default-src \'none\'; img-src data:">';

/**
 * Shows one message body in format tabs (PRD §Message viewer). Screens use it through
 * `LazyMessageViewer`, which keeps the viewer libraries out of the main bundle.
 */
@Component({
  selector: 'app-message-viewer',
  templateUrl: './message-viewer.html',
  styleUrl: './message-viewer.css',
  // The styles reach into CodeMirror and rendered Markdown; they are all scoped by the selector.
  encapsulation: ViewEncapsulation.None,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class MessageViewer {
  readonly content = input.required<string>();
  readonly kind = input<ContentKind>('text');
  readonly contentFormat = input<string | null>(null);
  readonly filePath = input<string | null>(null);
  /** Replacements of an Edit (one) or MultiEdit call; enables the Diff tab. */
  readonly edits = input<readonly Edit[] | null>(null);

  private readonly sanitizer = inject(DomSanitizer);

  protected readonly analysis = computed(() =>
    analyze({
      content: this.content(),
      kind: this.kind(),
      contentFormat: this.contentFormat(),
      filePath: this.filePath(),
      edits: this.edits(),
    }),
  );

  /** The remembered tab of this content kind when it applies, else the detected one. */
  protected readonly tab = linkedSignal<TabId>(() => {
    const { tabs, defaultTab } = this.analysis();
    const stored = readTab(this.kind());
    return tabs.find((t) => t.id === stored)?.id ?? defaultTab;
  });

  protected readonly markdownSource = signal(false);
  protected readonly sideBySide = signal(false);
  protected readonly copied = signal<'no' | 'yes' | 'failed'>('no');

  protected readonly rendered = computed(() => {
    if (this.tab() !== 'markdown' || this.markdownSource()) {
      return null;
    }
    const { html, headings } = renderMarkdown(this.content());
    return {
      // Already sanitized by DOMPurify; Angular's own sanitizer would drop the heading ids.
      html: this.sanitizer.bypassSecurityTrustHtml(html),
      outline: headings.length >= OUTLINE_MIN_HEADINGS ? headings : [],
    };
  });

  protected readonly preview = computed(() =>
    this.tab() === 'html'
      ? this.sanitizer.bypassSecurityTrustHtml(PREVIEW_POLICY + sanitize(this.content(), true))
      : null,
  );

  /** What the current tab shows in a code view, or null for the rendered and diff tabs. */
  private readonly code = computed<{ text: string; language: LanguageId | null } | null>(() => {
    const { json, yaml, language } = this.analysis();
    switch (this.tab()) {
      case 'raw':
        return { text: this.content(), language: null };
      case 'json':
        return { text: json ?? '', language: 'json' };
      case 'yaml':
        return { text: yaml ?? '', language: 'yaml' };
      case 'code':
        return { text: this.content(), language };
      case 'markdown':
        return this.markdownSource() ? { text: this.content(), language: 'markdown' } : null;
      default:
        return null;
    }
  });

  /** True when the current tab has code views, hence the editor search panel. */
  protected readonly inEditor = computed(() => this.code() !== null || this.tab() === 'diff');

  private readonly editorHost = viewChild<ElementRef<HTMLElement>>('editor');
  private readonly markdownHost = viewChild<ElementRef<HTMLElement>>('markdownBody');
  private readonly frame = viewChild<ElementRef<HTMLIFrameElement>>('frame');
  private views: EditorView[] = [];

  constructor() {
    afterRenderEffect((onCleanup) => {
      const host = this.editorHost()?.nativeElement;
      const code = this.code();
      const edits = this.tab() === 'diff' ? (this.edits() ?? []) : [];
      const sideBySide = this.sideBySide();
      const language = languageOfPath(this.filePath()) ?? this.analysis().language;
      if (!host) {
        return;
      }
      const destroy: (() => void)[] = [];
      this.views = [];
      if (code) {
        const view = createView(host, code.text, code.language);
        this.views.push(view);
        destroy.push(() => view.destroy());
      } else {
        for (const edit of edits) {
          const diff = createDiff(host, edit.oldString, edit.newString, language, sideBySide);
          this.views.push(...diff.views);
          destroy.push(() => diff.destroy());
        }
      }
      onCleanup(() => destroy.forEach((d) => d()));
    });
  }

  protected select(tab: TabId): void {
    this.tab.set(tab);
    this.copied.set('no');
    storeTab(this.kind(), tab);
  }

  protected openSearch(): void {
    this.views.forEach((view) => openSearchPanel(view));
  }

  protected find(term: string): void {
    const root =
      this.markdownHost()?.nativeElement ?? this.frame()?.nativeElement.contentDocument?.body;
    if (root) {
      findNext(root, term);
    }
  }

  /** Copies what the tab shows; the Diff tab copies the new text. */
  protected async copy(): Promise<void> {
    const text =
      this.tab() === 'diff'
        ? (this.edits() ?? []).map((e) => e.newString).join('\n')
        : (this.code()?.text ?? this.content());
    try {
      await navigator.clipboard.writeText(text);
      this.copied.set('yes');
    } catch {
      this.copied.set('failed');
    }
  }

  protected jump(id: string): void {
    this.markdownHost()?.nativeElement.querySelector(`#${id}`)?.scrollIntoView({ block: 'start' });
  }
}
