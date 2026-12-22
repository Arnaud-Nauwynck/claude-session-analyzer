import { Component } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { AgGridAngular } from 'ag-grid-angular';
import type { ColDef, GridApi } from 'ag-grid-community';
import type { Row } from './grid-model';
import './register-modules';
import { TreeCell, TreeState } from './tree-cell';

/** A subagent tree (`depth` from 1): a > b > c, and `ab`, whose path starts like `a`. */
const AGENTS: Row[] = [
  { path: 'a', depth: 1, label: 'Explore' },
  { path: 'a/b', depth: 2, label: 'Plan' },
  { path: 'a/b/c', depth: 3, label: 'Review' },
  { path: 'ab', depth: 1, label: '' },
];

const toggled = vi.fn();

@Component({
  imports: [AgGridAngular],
  template: `<ag-grid-angular
    style="height: 400px"
    [gridOptions]="tree.gridOptions"
    [columnDefs]="columns"
    [rowData]="rows"
    (gridReady)="api = $event.api"
  />`,
})
class Host {
  tree = new TreeState();
  rows = AGENTS;
  columns: ColDef[] = [
    {
      field: 'label',
      cellRenderer: TreeCell,
      cellRendererParams: () => ({ tree: this.tree, toggled }),
    },
  ];
  api!: GridApi;
}

describe('TreeCell', () => {
  let fixture: ComponentFixture<Host>;

  const root = () => fixture.nativeElement as HTMLElement;
  const row = (index: number) => root().querySelector(`.ag-row[row-index="${index}"]`);
  const chevron = (index: number) => row(index)!.querySelector('button');
  const paths = () => {
    const { api } = fixture.componentInstance;
    return Array.from(
      { length: api.getDisplayedRowCount() },
      (_, i) => api.getDisplayedRowAtIndex(i)!.data.path as string,
    );
  };

  async function settle(): Promise<void> {
    for (let i = 0; i < 3; i++) {
      fixture.detectChanges();
      await new Promise((resolve) => setTimeout(resolve, 20));
    }
  }

  async function create(setup: (host: Host) => void = () => {}): Promise<void> {
    fixture = TestBed.createComponent(Host);
    setup(fixture.componentInstance);
    await settle();
    await vi.waitFor(() => expect(row(0)?.querySelector('.name')).toBeTruthy());
  }

  afterEach(() => {
    fixture.destroy();
    toggled.mockReset();
  });

  it('indents by depth, with a chevron on parents, an icon and the name', async () => {
    await create();
    const indent = (i: number) => row(i)!.querySelector<HTMLElement>('.d-flex')!.style.paddingLeft;
    expect([0, 1, 2, 3].map(indent)).toEqual(['0rem', '1.25rem', '2.5rem', '0rem']);
    expect([0, 1, 2, 3].map((i) => !!chevron(i))).toEqual([true, true, false, false]);
    expect(row(0)!.querySelector('.name')!.textContent).toBe('Explore');
    // No value: the last path segment.
    expect(row(3)!.querySelector('.name')!.textContent).toBe('ab');
    expect(row(0)!.querySelector('[data-icon="agent"]')).not.toBeNull();
  });

  it('hides all descendants of a collapsed row, and only those', async () => {
    await create();
    chevron(0)!.click();
    await settle();
    expect(paths()).toEqual(['a', 'ab']);
    expect(chevron(0)!.getAttribute('aria-expanded')).toBe('false');
    expect(chevron(0)!.textContent!.trim()).toBe('▸');
    expect(toggled).toHaveBeenLastCalledWith(AGENTS[0], false);

    chevron(0)!.click();
    await settle();
    expect(paths()).toEqual(['a', 'a/b', 'a/b/c', 'ab']);
    expect(chevron(0)!.getAttribute('aria-expanded')).toBe('true');
    expect(toggled).toHaveBeenLastCalledWith(AGENTS[0], true);
  });

  it('keeps a collapsed child closed when its parent reopens', async () => {
    await create();
    const { tree, api } = fixture.componentInstance;
    tree.setExpanded(api, 'a/b', false);
    tree.setExpanded(api, 'a', false);
    tree.setExpanded(api, 'a', true);
    await settle();
    expect(paths()).toEqual(['a', 'a/b', 'ab']);
    expect(chevron(1)!.getAttribute('aria-expanded')).toBe('false');
  });

  it('takes folders and files from isDir, even before children are loaded', async () => {
    await create((host) => {
      host.tree = new TreeState(['src']);
      host.rows = [
        { path: 'src', depth: 1, isDir: true },
        { path: 'README.md', depth: 1, isDir: false },
      ];
    });
    expect(chevron(0)!.getAttribute('aria-expanded')).toBe('false');
    expect(chevron(1)).toBeNull();
    expect(row(0)!.querySelector('[data-icon="folder"]')).not.toBeNull();
    expect(row(1)!.querySelector('[data-icon="file"]')).not.toBeNull();
  });
});
