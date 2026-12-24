import { ChangeDetectionStrategy, Component } from '@angular/core';
import { Cell } from '../../grid/cell-renderers';

/**
 * The excerpt of a hit. The server sends it as HTML, escaped, with `<mark>` around the matching
 * words; the `innerHTML` binding sanitizes it once more.
 */
@Component({
  selector: 'app-snippet-cell',
  template: `<div class="text-wrap text-break lh-sm py-1" [innerHTML]="text()"></div>`,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SnippetCell extends Cell {}
