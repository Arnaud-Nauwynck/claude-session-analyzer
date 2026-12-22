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
  {
    path: 'extracts/:extractId',
    component: Screen,
    data: { title: 'Extract explorer', description: 'Any extract across sessions.' },
  },
  {
    path: 'patterns',
    component: Screen,
    data: { title: 'Tool patterns', description: 'Pattern list, editor and live preview.' },
  },
  {
    path: 'stats/patterns',
    component: Screen,
    data: { title: 'Pattern stats', description: 'Statistics per pattern (E17).' },
  },
  {
    path: 'search',
    component: Screen,
    data: { title: 'Search', description: 'Full-text hits (E16).' },
  },
  {
    path: 'index',
    component: Screen,
    data: {
      title: 'Index status',
      description: 'Last runs, skipped lines, drift report and running jobs.',
    },
  },
  {
    path: '**',
    component: Screen,
    data: { title: 'Not found', description: 'No screen at this address.' },
  },
];
