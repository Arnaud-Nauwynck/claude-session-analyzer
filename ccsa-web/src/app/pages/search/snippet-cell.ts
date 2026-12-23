import { ChangeDetectionStrategy, Component, signal } from '@angular/core';
import type { ICellRendererAngularComp } from 'ag-grid-angular';
import type { ICellRendererParams } from 'ag-grid-community';

/**
 * The excerpt of a hit. The server sends it as HTML, escaped, with `<mark>` around the matching
 * words; the `innerHTML` binding sanitizes it once more.
 */
@Component({
  selector: 'app-snippet-cell',
  template: `<div class="text-wrap text-break lh-sm py-1" [innerHTML]="html()"></div>`,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SnippetCell implements ICellRendererAngularComp {
  protected readonly html = signal('');

  agInit(params: ICellRendererParams): void {
    this.html.set(String(params.value ?? ''));
  }

  refresh(params: ICellRendererParams): boolean {
    this.agInit(params);
    return true;
  }
}
