/**
 * AG Grid Community, registered once for every grid. Components with a grid import this file, not
 * `app.config`, so that AG Grid stays out of the initial bundle and loads with the first grid.
 */
import { AllCommunityModule, ModuleRegistry } from 'ag-grid-community';

ModuleRegistry.registerModules([AllCommunityModule]);
