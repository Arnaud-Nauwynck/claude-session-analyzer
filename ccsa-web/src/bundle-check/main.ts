/**
 * Entry used only by `scripts/check-bundle.mjs`: an app that shows the lazy viewer. No screen of
 * the real app uses the viewer yet, so checking the real main bundle alone would prove nothing.
 * The samples also make it a page to try the viewer in a browser.
 */
import { ChangeDetectionStrategy, Component } from '@angular/core';
import { bootstrapApplication } from '@angular/platform-browser';
import { LazyMessageViewer } from '../app/viewer/lazy-message-viewer';

@Component({
  selector: 'app-root',
  imports: [LazyMessageViewer],
  template: `
    <app-lazy-message-viewer kind="assistant-text" [content]="markdown" />
    <app-lazy-message-viewer kind="tool-input" filePath="/src/A.java" [content]="input" [edits]="edits" />
    <app-lazy-message-viewer kind="tool-result" [content]="html" />
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
class BundleCheck {
  protected readonly markdown = [
    '# Title',
    '## Tasks',
    '- [x] done\n- [ ] open',
    '## Table',
    '| a | b |\n|---|---|\n| 1 | 2 |',
    '## Code',
    '```java\nclass A { int x = 1; }\n```',
    '<img src="x" onerror="document.title = \'XSS\'">',
  ].join('\n\n');
  protected readonly input = '{"file_path":"/src/A.java","old_string":"int x = 1;"}';
  protected readonly edits = [
    { oldString: 'class A {\n  int x = 1;\n}', newString: 'class A {\n  int x = 2;\n}' },
  ];
  protected readonly html =
    '<html><body><h1>Preview</h1><script>parent.document.title = "XSS"</script></body></html>';
}

void bootstrapApplication(BundleCheck);
