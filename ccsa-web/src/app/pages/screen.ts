import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

/**
 * Placeholder for a screen whose content lands in later beads. Route parameters and route data
 * reach it as signal inputs (`withComponentInputBinding`), so every screen already receives its
 * URL parameters the way the final components will.
 */
@Component({
  selector: 'app-screen',
  template: `
    <h1>{{ title() }}</h1>
    @if (description()) {
      <p class="muted">{{ description() }}</p>
    }
    <dl class="route-params">
      @for (entry of params(); track entry.name) {
        <dt>{{ entry.name }}</dt>
        <dd>{{ entry.value }}</dd>
      }
    </dl>
  `,
  styles: `
    .route-params {
      display: grid;
      grid-template-columns: max-content 1fr;
      gap: 0.25rem 1rem;
      max-width: 40rem;
    }
    dt {
      font-weight: 600;
    }
    dd {
      margin: 0;
      font-family: ui-monospace, monospace;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Screen {
  readonly title = input.required<string>();
  readonly description = input<string>('');

  readonly id = input<string>();
  readonly tab = input<string>();
  readonly pathId = input<string>();
  readonly extractId = input<string>();

  protected readonly params = computed(() =>
    [
      { name: 'id', value: this.id() },
      { name: 'tab', value: this.tab() },
      { name: 'pathId', value: this.pathId() },
      { name: 'extractId', value: this.extractId() },
    ].filter((entry): entry is { name: string; value: string } => entry.value !== undefined),
  );
}
