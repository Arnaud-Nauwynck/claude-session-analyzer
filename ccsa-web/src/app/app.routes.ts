import { Routes, UrlMatchResult, UrlSegment } from '@angular/router';
import { Screen } from './pages/screen';

/** `sessions/:id` and `sessions/:id/:tab`. */
export function sessionMatcher(segments: UrlSegment[]): UrlMatchResult | null {
  const [root, id, tab] = segments;
  if (root?.path !== 'sessions' || !id || segments.length > 3) {
    return null;
  }
  return { consumed: segments, posParams: tab ? { id, tab } : { id } };
}

/**
 * Client routes (PRD §Angular client). Each screen is a placeholder until its bead lands; the
 * route shape and parameter names are final. Titles come from route data.
 */
export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'projects' },
  {
    path: 'projects',
    title: 'Projects',
    loadComponent: () => import('./pages/projects').then((m) => m.ProjectsPage),
  },
  {
    path: 'sessions',
    title: 'Sessions',
    loadComponent: () => import('./pages/sessions').then((m) => m.SessionsPage),
  },
  {
    // One route for `sessions/:id` and `sessions/:id/:tab`, so that changing tabs keeps the page.
    matcher: sessionMatcher,
    title: 'Session detail',
    loadComponent: () => import('./pages/session/session-detail').then((m) => m.SessionDetailPage),
  },
  {
    path: 'projects/:id/files',
    title: 'File tree',
    loadComponent: () => import('./pages/files').then((m) => m.FilesPage),
  },
  {
    path: 'projects/:id/files/:pathId',
    title: 'File focus',
    loadComponent: () => import('./pages/focus/focus').then((m) => m.FocusPage),
  },
  { path: 'extracts', pathMatch: 'full', redirectTo: 'extracts/E03' },
  {
    path: 'extracts/:extractId',
    title: 'Extract explorer',
    loadComponent: () => import('./pages/extracts').then((m) => m.ExtractsPage),
  },
  {
    path: 'patterns',
    title: 'Tool patterns',
    loadComponent: () => import('./pages/patterns/patterns').then((m) => m.PatternsPage),
  },
  {
    path: 'stats/patterns',
    title: 'Pattern stats',
    loadComponent: () =>
      import('./pages/pattern-stats/pattern-stats').then((m) => m.PatternStatsPage),
  },
  {
    path: 'search',
    title: 'Search',
    loadComponent: () => import('./pages/search/search').then((m) => m.SearchPage),
  },
  {
    path: 'index',
    title: 'Index status',
    loadComponent: () => import('./pages/index-status/index-status').then((m) => m.IndexStatusPage),
  },
  {
    path: '**',
    component: Screen,
    data: { title: 'Not found', description: 'No screen at this address.' },
  },
];
