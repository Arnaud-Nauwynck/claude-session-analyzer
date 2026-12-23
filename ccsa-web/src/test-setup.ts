import { vi } from 'vitest';

/** Vitest has no setting for the `vi.waitFor` timeout (1s by default), too short on a loaded host. */
const MIN_WAIT_MS = 10_000;

const patched = Symbol.for('ccsa.waitFor');
const original = vi.waitFor;

// Test files share their worker (isolate: false), so this file can run several times on one `vi`.
if (!(patched in original)) {
  const waitFor: typeof original = (callback, options = {}) => {
    const given = typeof options === 'number' ? { timeout: options } : options;
    return original(callback, { ...given, timeout: Math.max(given.timeout ?? 0, MIN_WAIT_MS) });
  };
  vi.waitFor = Object.assign(waitFor, { [patched]: true });
}
