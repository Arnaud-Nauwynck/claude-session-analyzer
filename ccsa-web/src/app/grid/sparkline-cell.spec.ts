import { ComponentFixture, TestBed } from '@angular/core/testing';
import { SparklineCell, SparklineCellParams } from './sparkline-cell';

describe('SparklineCell', () => {
  let fixture: ComponentFixture<SparklineCell>;

  const params = (value: unknown, extra: Partial<SparklineCellParams> = {}) =>
    ({ value, ...extra }) as SparklineCellParams;
  const find = (selector: string) =>
    (fixture.nativeElement as HTMLElement).querySelector(selector);
  const points = () => find('polyline')!.getAttribute('points')!.split(' ');

  function render(value: unknown, extra?: Partial<SparklineCellParams>): void {
    fixture = TestBed.createComponent(SparklineCell);
    fixture.componentInstance.agInit(params(value, extra));
    fixture.detectChanges();
  }

  it('scales the values to the box, with a last-value dot and a min/max tooltip', () => {
    render([0, 10, 5]);
    expect(find('svg')!.getAttribute('viewBox')).toBe('0 0 100 20');
    expect(points()).toEqual(['3,17', '50,3', '97,10']);
    expect(find('path')!.getAttribute('d')).toBe('M97,10h0');
    expect(find('title')!.textContent).toBe('min 0, max 10');
    expect(find('svg')!.getAttribute('aria-label')).toBe('min 0, max 10');
  });

  it('keeps the last 30 days only', () => {
    render([1000, ...Array.from({ length: 30 }, (_, i) => i)]);
    expect(points().length).toBe(30);
    expect(find('title')!.textContent).toBe('min 0, max 29');
  });

  it('draws constant and single values as a middle line', () => {
    render([4, 4]);
    expect(points()).toEqual(['3,10', '97,10']);
    render([7]);
    expect(points()).toEqual(['3,10', '97,10']);
  });

  it('can leave out the dot', () => {
    render([1, 2], { lastDot: false });
    expect(find('polyline')).not.toBeNull();
    expect(find('path')).toBeNull();
  });

  it('draws nothing without values, and redraws on refresh', () => {
    for (const value of [undefined, null, [], 'x']) {
      render(value);
      expect(find('svg')).toBeNull();
    }
    expect(fixture.componentInstance.refresh(params([1, 3]))).toBe(true);
    fixture.detectChanges();
    expect(find('title')!.textContent).toBe('min 1, max 3');
  });
});
