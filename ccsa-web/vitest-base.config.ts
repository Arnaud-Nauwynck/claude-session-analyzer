import { defineConfig } from 'vitest/config';

export default defineConfig({
  test: {
    // Specs that render AG Grid in jsdom take seconds, and several times longer on a loaded host
    // (parallel Maven build, one worker per core). Vitest's 5s default is too short for them.
    testTimeout: 30_000,
  },
});
