import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { ThemeService } from './theme/theme.service';

interface NavItem {
  readonly label: string;
  readonly path: string;
}

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  templateUrl: './app.html',
  styleUrl: './app.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class App {
  protected readonly theme = inject(ThemeService);

  protected readonly nav: readonly NavItem[] = [
    { label: 'Projects', path: '/projects' },
    { label: 'Sessions', path: '/sessions' },
    { label: 'Patterns', path: '/patterns' },
    { label: 'Pattern stats', path: '/stats/patterns' },
    { label: 'Search', path: '/search' },
    { label: 'Index', path: '/index' },
  ];
}
