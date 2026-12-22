import { Routes } from '@angular/router';
import { Screen } from './pages/screen';

/**
 * Client routes (PRD §Angular client). Each screen is a placeholder until its bead lands; the
 * route shape and parameter names are final. Titles come from route data.
 */
export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'projects' },
  {
    path: 'projects',
    component: Screen,
    data: {
      title: 'Projects',
      description: 'Projects with sessions, last activity, tokens and top patterns.',
    },
  },
  {
    path: 'sessions',
    component: Screen,
    data: { title: 'Sessions', description: 'All sessions (E01).' },
  },
  {
    path: 'sessions/:id',
    component: Screen,
    data: { title: 'Session detail', description: 'Header and tabs for one session.' },
  },
  {
    path: 'sessions/:id/:tab',
    component: Screen,
    data: { title: 'Session detail', description: 'Header and tabs for one session.' },
  },
  {
    path: 'projects/:id/files',
    component: Screen,
    data: { title: 'File tree', description: 'Project directory and file structure (E18).' },
  },
  {
    path: 'projects/:id/files/:pathId',
    component: Screen,
    data: { title: 'File focus', description: 'Counters and activity for one file or directory.' },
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
