import { provideHttpClient, withFetch } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { BASE_PATH } from '../../api/variables';
import { JobWatcher, RECONNECT_MS } from './job-watcher';

const event = (state: string) => `event:job\nid:7\ndata:{"state":"${state}"}\n\n`;

describe('JobWatcher', () => {
  let streams: ReadableStreamDefaultController<Uint8Array>[];
  let urls: string[];
  let status: number;

  beforeEach(() => {
    streams = [];
    urls = [];
    status = 200;
    // The real fetch backend over a faked fetch, to cover the reading of a partial body.
    vi.stubGlobal('fetch', async (url: string) => {
      urls.push(url);
      const body = new ReadableStream<Uint8Array>({ start: (c) => void streams.push(c) });
      return new Response(body, { status });
    });
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withFetch()), { provide: BASE_PATH, useValue: '' }],
    });
  });
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  const send = (text: string) => streams.at(-1)!.enqueue(new TextEncoder().encode(text));

  const watch = () => {
    const result = { states: [] as string[], complete: false, failed: false };
    TestBed.inject(JobWatcher)
      .watch(7)
      .subscribe({
        next: (j) => result.states.push(j.state!),
        complete: () => (result.complete = true),
        error: () => (result.failed = true),
      });
    return result;
  };

  it('emits each state as it arrives and completes once the job ends', async () => {
    const result = watch();
    await vi.waitFor(() => expect(streams.length).toBe(1));
    expect(urls).toEqual(['/api/v1/jobs/7/events']);

    const running = event('RUNNING');
    send(running.slice(0, 20));
    send(running.slice(20));
    await vi.waitFor(() => expect(result.states).toEqual(['RUNNING']));
    send(event('SUCCEEDED'));

    await vi.waitFor(() => expect(result.complete).toBe(true));
    expect(result.states).toEqual(['RUNNING', 'SUCCEEDED']);
  });

  it('reconnects when the stream ends before the job does', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    const result = watch();
    await vi.waitFor(() => expect(streams.length).toBe(1));
    send(event('RUNNING'));
    streams[0].close();
    await vi.waitFor(() => expect(result.states).toEqual(['RUNNING']));

    await vi.advanceTimersByTimeAsync(RECONNECT_MS);

    await vi.waitFor(() => expect(streams.length).toBe(2));
    expect(result.failed).toBe(false);
  });

  it('fails when the server refuses the stream', async () => {
    status = 404;
    const result = watch();
    await vi.waitFor(() => expect(streams.length).toBe(1));
    streams[0].close();

    await vi.waitFor(() => expect(result.failed).toBe(true));
  });
});
