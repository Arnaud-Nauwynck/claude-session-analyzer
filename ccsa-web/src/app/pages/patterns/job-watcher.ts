import { HttpErrorResponse, HttpEventType } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, Subscription } from 'rxjs';
import { JobsService } from '../../api/api/jobs.service';
import type { Job } from '../../api/model/job';

/** True once a job has succeeded or failed. */
export const isFinished = (job: Job): boolean =>
  job.state === 'SUCCEEDED' || job.state === 'FAILED';

/** Wait before asking again for a stream that broke off. */
export const RECONNECT_MS = 3000;

/**
 * The progress of background jobs, from the server-sent events of `/jobs/{id}/events`. They are
 * read through the API client (HttpClient), because an EventSource cannot send the bearer token.
 */
@Injectable({ providedIn: 'root' })
export class JobWatcher {
  private readonly jobsApi = inject(JobsService);

  /** The job at each change; completes after the finished state. */
  watch(id: number): Observable<Job> {
    return new Observable<Job>((subscriber) => {
      let request: Subscription | undefined;
      let retry: ReturnType<typeof setTimeout> | undefined;
      const reconnect = () => (retry = setTimeout(connect, RECONNECT_MS));

      const connect = () => {
        let read = 0; // how much of the stream has been handled
        /** Emits the events completed since the last call; `text` is the whole stream so far. */
        const handle = (text: string) => {
          const end = /\r?\n\r?\n/g;
          end.lastIndex = read;
          while (!subscriber.closed && end.exec(text)) {
            const job = parseJob(text.slice(read, end.lastIndex));
            read = end.lastIndex;
            if (job) {
              subscriber.next(job);
              if (isFinished(job)) {
                subscriber.complete();
              }
            }
          }
        };
        // Asking for `text/event-stream` makes the client read the body as text.
        request = this.jobsApi.streamJobEvents({ id }, 'events', true).subscribe({
          next: (event) => {
            if (event.type === HttpEventType.DownloadProgress) {
              handle((event as { partialText?: string }).partialText ?? '');
            } else if (event.type === HttpEventType.Response) {
              handle((event.body as unknown as string | null) ?? '');
            }
          },
          error: (error: HttpErrorResponse) => {
            // No answer, or a stream cut short: try again. A refusal is final.
            if (error.status === 0 || error.status < 300) {
              reconnect();
            } else {
              subscriber.error(new Error(`lost the progress of job ${id}`));
            }
          },
          complete: () => {
            if (!subscriber.closed) {
              reconnect();
            }
          },
        });
      };
      connect();

      return () => {
        clearTimeout(retry);
        request?.unsubscribe();
      };
    });
  }
}

/** The job of one event block, or null for a comment or another event. */
function parseJob(block: string): Job | null {
  let name = '';
  const data: string[] = [];
  for (const line of block.split(/\r?\n/)) {
    if (line.startsWith('event:')) {
      name = line.slice(6).trim();
    } else if (line.startsWith('data:')) {
      data.push(line.slice(5));
    }
  }
  return name === 'job' && data.length ? (JSON.parse(data.join('\n')) as Job) : null;
}
