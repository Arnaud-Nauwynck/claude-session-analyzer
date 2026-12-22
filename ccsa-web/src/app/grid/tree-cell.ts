/**
 * Tree data in a client-side grid, without AG Grid Enterprise. The rows come in tree order (each
 * after its parent) and carry `path` (`/` separated, extending the parent's) and `depth`. Use one
 * `TreeState` per grid: spread its `gridOptions` into the grid and give it to `TreeCell`. Sorting
 * the grid would break the tree order, so keep its columns unsortable or sort among siblings.
 */
import { ChangeDetectionStrategy, Component, computed } from '@angular/core';
import type { GridApi, GridOptions, ICellRendererParams } from 'ag-grid-community';
import { Cell } from './cell-renderers';
import type { Row } from './grid-model';

const pathOf = (row: Row | undefined): string =>
  typeof row?.['path'] === 'string' ? row['path'] : '';

/** Which rows are collapsed, and the external filter hiding their descendants. */
export class TreeState {
  private readonly collapsed: Set<string>;

  /** `collapsed`: the paths closed from the start. */
  constructor(collapsed: Iterable<string> = []) {
    this.collapsed = new Set(collapsed);
  }

  readonly gridOptions: Pick<GridOptions, 'isExternalFilterPresent' | 'doesExternalFilterPass'> = {
    isExternalFilterPresent: () => this.collapsed.size > 0,
    doesExternalFilterPass: (node) => !this.isHidden(pathOf(node.data as Row | undefined)),
  };

  isExpanded(path: string): boolean {
    return !this.collapsed.has(path);
  }

  /** True when an ancestor of the path is collapsed. */
  isHidden(path: string): boolean {
    for (let i = path.indexOf('/'); i >= 0; i = path.indexOf('/', i + 1)) {
      if (this.collapsed.has(path.slice(0, i))) {
        return true;
      }
    }
    return false;
  }

  /** Records the state of a row without refiltering, for rows about to be handed to the grid. */
  mark(path: string, expanded: boolean): void {
    if (expanded) {
      this.collapsed.delete(path);
    } else {
      this.collapsed.add(path);
    }
  }

  setExpanded(api: GridApi, path: string, expanded: boolean): void {
    if (expanded === this.isExpanded(path)) {
      return;
    }
    this.mark(path, expanded);
    api.onFilterChanged();
    // Redraws the chevrons: the filter keeps the cells of the rows that stay.
    api.refreshCells({ force: true });
  }
}

export interface TreeCellParams extends ICellRendererParams {
  tree: TreeState;
  /** The `depth` of the roots: 1 (the default) for the subagent tree. */
  rootDepth?: number;
  /** The user opened or closed a row, for instance to load its children. */
  toggled?: (row: Row, expanded: boolean) => void;
}

const ICONS = { folder: '📁', file: '📄', agent: '🤖' };

/**
 * Indent, expand/collapse chevron, icon and name (the cell value, or else the last path segment).
 * A row has a chevron if its `hasChildren` or `isDir` field says so (children may not be loaded
 * yet), or, without those fields, if the grid holds a row below it. The icon is a folder or a file
 * for rows with `isDir`, an agent for the others.
 */
@Component({
  selector: 'app-tree-cell',
  template: `
    @if (node(); as n) {
      <div class="d-flex align-items-center gap-1" [style.padding-left.rem]="n.level * 1.25">
        <span class="slot flex-shrink-0 text-center">
          @if (n.hasChildren) {
            <button
              type="button"
              class="btn btn-link text-reset text-decoration-none border-0 p-0 w-100"
              [attr.aria-expanded]="n.expanded"
              [attr.aria-label]="(n.expanded ? 'Collapse ' : 'Expand ') + n.name"
              (click)="toggle($event)"
            >
              {{ n.expanded ? '▾' : '▸' }}
            </button>
          }
        </span>
        <span class="flex-shrink-0" aria-hidden="true" [attr.data-icon]="n.icon">{{
          icons[n.icon]
        }}</span>
        <span class="name text-truncate" [title]="n.name">{{ n.name }}</span>
      </div>
    }
  `,
  styles: `
    .slot {
      width: 1rem;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TreeCell extends Cell<TreeCellParams> {
  protected readonly icons = ICONS;

  protected readonly node = computed(() => {
    const params = this.params();
    const row = params?.data as Row | undefined;
    if (!params || !row) {
      return null;
    }
    const path = pathOf(row);
    const depth = row['depth'];
    const isDir = row['isDir'];
    const icon: keyof typeof ICONS =
      typeof isDir !== 'boolean' ? 'agent' : isDir ? 'folder' : 'file';
    return {
      name: this.text() || path.slice(path.lastIndexOf('/') + 1),
      level: Math.max(0, (typeof depth === 'number' ? depth : 0) - (params.rootDepth ?? 1)),
      hasChildren: hasChildren(params.api, row),
      expanded: params.tree.isExpanded(path),
      icon,
    };
  });

  protected toggle(event: Event): void {
    event.stopPropagation();
    const { api, tree, data, toggled } = this.params()!;
    const path = pathOf(data as Row);
    const expanded = !tree.isExpanded(path);
    tree.setExpanded(api, path, expanded);
    toggled?.(data as Row, expanded);
  }
}

function hasChildren(api: GridApi, row: Row): boolean {
  const flag = row['hasChildren'] ?? row['isDir'];
  if (typeof flag === 'boolean') {
    return flag;
  }
  const prefix = `${pathOf(row)}/`;
  let found = false;
  api.forEachNode((node) => {
    found ||= pathOf(node.data as Row | undefined).startsWith(prefix);
  });
  return found;
}
