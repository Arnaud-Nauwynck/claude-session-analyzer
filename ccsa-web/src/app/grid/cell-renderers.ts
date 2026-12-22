import { ChangeDetectionStrategy, Component, signal } from '@angular/core';
import type { ICellRendererAngularComp } from 'ag-grid-angular';
import type { ICellRendererParams } from 'ag-grid-community';
import type { Row } from './grid-model';

/** Base of the renderers: AG Grid hands in the cell through `agInit` and `refresh`. */
export abstract class Cell<
  P extends ICellRendererParams = ICellRendererParams,
> implements ICellRendererAngularComp {
  protected readonly params = signal<P | null>(null);

  agInit(params: P): void {
    this.params.set(params);
  }

  refresh(params: P): boolean {
    this.params.set(params);
    return true;
  }

  protected text(): string {
    const value = this.params()?.value;
    return value == null ? '' : String(value);
  }

  /** A string field of the row, or '' (the row is absent while its block loads). */
  protected field(name: string | undefined): string {
    const value = name ? (this.params()?.data as Row | undefined)?.[name] : undefined;
    return typeof value === 'string' ? value : '';
  }
}

export interface PathCellParams extends ICellRendererParams {
  /** Row field holding the absolute path. */
  absoluteField?: string;
  /** Row field holding the repo-relative path. */
  relativeField?: string;
}

/** Repo-relative text, absolute path in the tooltip and on the clipboard. */
@Component({
  selector: 'app-path-cell',
  template: `
    @if (shown()) {
      <span class="text" [title]="absolute()">{{ shown() }}</span>
      <button type="button" title="Copy path" aria-label="Copy path" (click)="copy($event)">
        {{ copied() ? '✓' : '⧉' }}
      </button>
    }
  `,
  styles: `
    :host {
      display: flex;
      align-items: center;
      gap: 0.25rem;
      min-width: 0;
    }
    .text {
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }
    button {
      margin-left: auto;
      border: 0;
      background: none;
      color: inherit;
      cursor: pointer;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PathCell extends Cell<PathCellParams> {
  protected readonly copied = signal(false);

  protected shown(): string {
    return this.field(this.params()?.relativeField) || this.text();
  }

  protected absolute(): string {
    return this.field(this.params()?.absoluteField) || this.text();
  }

  protected copy(event: Event): void {
    event.stopPropagation();
    void navigator.clipboard?.writeText(this.absolute()).then(() => this.copied.set(true));
  }

  override refresh(params: PathCellParams): boolean {
    this.copied.set(false);
    return super.refresh(params);
  }
}

/** A coloured chip for a tool call status. */
@Component({
  selector: 'app-status-cell',
  template: `
    @if (text()) {
      <span class="chip" [attr.data-status]="text().toLowerCase()">{{ text().toLowerCase() }}</span>
    }
  `,
  styles: `
    .chip {
      --chip: var(--ccsa-muted);
      border: 1px solid var(--chip);
      background: color-mix(in srgb, var(--chip) 18%, transparent);
      border-radius: 1rem;
      padding: 0.1rem 0.5rem;
      white-space: nowrap;
    }
    .chip[data-status='ok'] {
      --chip: #16a34a;
    }
    .chip[data-status='error'] {
      --chip: #dc2626;
    }
    .chip[data-status='interrupted'] {
      --chip: #d97706;
    }
    .chip[data-status='orphan'] {
      --chip: #9333ea;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StatusCell extends Cell {}

/** A shell command: monospace, one line, the whole text in the tooltip. */
@Component({
  selector: 'app-command-cell',
  template: `<code [title]="text()">{{ text() }}</code>`,
  styles: `
    code {
      display: block;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
      font-family: ui-monospace, monospace;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CommandCell extends Cell {}

export interface RawEntryCellParams extends ICellRendererParams {
  open: (sessionId: string, entryUuid: string) => void;
}

/** A link opening the raw JSON of the row's transcript entry. */
@Component({
  selector: 'app-raw-entry-cell',
  template: `
    @if (text() && field('sessionId')) {
      <button type="button" [title]="'Show raw entry ' + text()" (click)="open($event)">
        {{ text().slice(0, 8) }}
      </button>
    }
  `,
  styles: `
    button {
      border: 0;
      padding: 0;
      background: none;
      color: var(--ccsa-accent);
      text-decoration: underline;
      font-family: ui-monospace, monospace;
      cursor: pointer;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class RawEntryCell extends Cell<RawEntryCellParams> {
  protected open(event: Event): void {
    event.stopPropagation();
    this.params()?.open(this.field('sessionId'), this.text());
  }
}
