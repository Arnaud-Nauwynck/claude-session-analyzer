import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { RouterLink } from '@angular/router';

export interface Crumb {
  readonly label: string;
  /** The query parameters of the level the crumb leads back to. */
  readonly params: Record<string, string | null>;
}

/** The opened groups of a grouped view; nothing at the top level. */
@Component({
  selector: 'app-group-crumbs',
  imports: [RouterLink],
  template: `
    @if (crumbs().length > 1) {
      <nav aria-label="Opened groups">
        <ol class="breadcrumb mb-2">
          @for (crumb of crumbs(); track $index) {
            @if ($last) {
              <li class="breadcrumb-item active" aria-current="page">{{ crumb.label }}</li>
            } @else {
              <li class="breadcrumb-item">
                <a [routerLink]="[]" [queryParams]="crumb.params" queryParamsHandling="merge">{{
                  crumb.label
                }}</a>
              </li>
            }
          }
        </ol>
      </nav>
    }
  `,
  host: { class: 'd-block' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class GroupCrumbs {
  readonly crumbs = input.required<readonly Crumb[]>();
}
