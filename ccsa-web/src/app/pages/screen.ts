import { ChangeDetectionStrategy, Component, input } from '@angular/core';

/** A screen that is only a message, such as "Not found". Its texts come from the route data. */
@Component({
  selector: 'app-screen',
  template: `
    <h1>{{ title() }}</h1>
    @if (description()) {
      <p class="text-body-secondary">{{ description() }}</p>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Screen {
  readonly title = input.required<string>();
  readonly description = input<string>('');
}
