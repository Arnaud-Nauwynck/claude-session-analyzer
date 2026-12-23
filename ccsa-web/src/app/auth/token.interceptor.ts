import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { tap } from 'rxjs';
import { BASE_PATH } from '../api/variables';
import { TokenService } from './token.service';

/** Sends the bearer token with API requests, and notes when the server refuses one. */
export const tokenInterceptor: HttpInterceptorFn = (request, next) => {
  // Only to our own API: the token must not reach any other address.
  if (!request.url.startsWith(`${inject(BASE_PATH) as string}/api/`)) {
    return next(request);
  }
  const tokens = inject(TokenService);
  const token = tokens.token();
  const sent = token
    ? request.clone({ setHeaders: { Authorization: `Bearer ${token}` } })
    : request;
  return next(sent).pipe(
    tap({
      error: (error: unknown) => {
        if (error instanceof HttpErrorResponse && error.status === 401) {
          tokens.refused.set(true);
        }
      },
    }),
  );
};
