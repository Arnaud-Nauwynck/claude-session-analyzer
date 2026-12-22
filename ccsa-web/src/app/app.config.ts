import { ApplicationConfig, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideHttpClient, withFetch } from '@angular/common/http';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { AllCommunityModule, ModuleRegistry } from 'ag-grid-community';
import { BASE_PATH } from './api/variables';

import { routes } from './app.routes';

// AG Grid Community: register once for every grid in the app.
ModuleRegistry.registerModules([AllCommunityModule]);

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(routes, withComponentInputBinding()),
    provideHttpClient(withFetch()),
    // The API is served from the same origin (ccsa-server, or the dev proxy in `ng serve`).
    { provide: BASE_PATH, useValue: '' },
  ],
};
