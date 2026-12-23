import { request } from '@playwright/test';

const API = 'http://127.0.0.1:7878/api/v1';
const INDEX_TIMEOUT_MS = 240_000;

interface Job {
  readonly state: string;
  readonly terminal: boolean;
  readonly error: string | null;
}

/**
 * Starts an index run on the seeded server and waits for its job to finish, so that every spec
 * sees the sessions of the corpus. The server itself is started by start-server.mjs.
 */
export default async function globalSetup(): Promise<void> {
  const api = await request.newContext();
  try {
    const started = await api.post(`${API}/index/run`);
    if (!started.ok()) {
      throw new Error(`POST /index/run answered ${started.status()}`);
    }
    const { id } = (await started.json()) as { id: number };
    const deadline = Date.now() + INDEX_TIMEOUT_MS;
    for (;;) {
      const job = (await (await api.get(`${API}/jobs/${id}`)).json()) as Job;
      if (job.terminal) {
        if (job.state !== 'SUCCEEDED') {
          throw new Error(`Index run ${job.state}: ${job.error ?? 'no error reported'}`);
        }
        break;
      }
      if (Date.now() > deadline) {
        throw new Error(`Index run ${id} did not finish in time (state ${job.state})`);
      }
      await new Promise((resolve) => setTimeout(resolve, 500));
    }
    const status = await (await api.get(`${API}/index/status`)).json();
    if (!(status.sessionCount > 0)) {
      throw new Error('The seeded index holds no sessions');
    }
  } finally {
    await api.dispose();
  }
}
