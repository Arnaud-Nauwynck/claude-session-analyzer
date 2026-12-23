import { DOCUMENT } from '@angular/common';
import { Injectable, inject, signal } from '@angular/core';

/** localStorage key holding the API token. */
export const TOKEN_STORAGE_KEY = 'ccsa.token';

/**
 * The bearer token the server asks for when it is not bound to loopback. It is kept in
 * localStorage, so that reloads and new tabs have it.
 */
@Injectable({ providedIn: 'root' })
export class TokenService {
  private readonly window = inject(DOCUMENT).defaultView;

  readonly token = signal(this.read());
  /** True once the server has refused a request for want of a valid token. */
  readonly refused = signal(false);

  /** Stores the token and reloads the page, so that every screen asks again with it. */
  use(token: string): void {
    this.store(token.trim());
    this.reload();
  }

  forget(): void {
    this.store('');
    this.reload();
  }

  reload(): void {
    this.window?.location.reload();
  }

  private read(): string {
    try {
      return this.window?.localStorage.getItem(TOKEN_STORAGE_KEY) ?? '';
    } catch {
      return ''; // storage disabled
    }
  }

  private store(token: string): void {
    this.token.set(token);
    try {
      if (token) {
        this.window?.localStorage.setItem(TOKEN_STORAGE_KEY, token);
      } else {
        this.window?.localStorage.removeItem(TOKEN_STORAGE_KEY);
      }
    } catch {
      // storage disabled: the token is lost on reload
    }
  }
}
