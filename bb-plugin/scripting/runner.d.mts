export type ScriptOutcome = {
  requests: number; completedRequests: number; elapsedMs: number; logs: string[];
  /** The agent's listeners on bot when the script ended, by event. */
  listeners: Record<string, number>;
  pending: number;
};

export type ScriptContext = {
  /** Aborted when the context ends, with the reason. */
  signal: AbortSignal;
  /** Resolves with the reason once the worker is gone. */
  ended: Promise<Error>;
  readonly listeners: Record<string, number>;
  readonly running: boolean;
  readonly closed: Error | undefined;
  close(error?: Error): void;
  /** Logs from listeners and timers while no script ran, since the last call. */
  takeIdleLogs(): string[];
  /** Rejects with the script's error and its outcome; a context that ended adds outstandingRequests. */
  run(options: { source: string; args?: unknown; maxOutputBytes?: number }): Promise<{ value: unknown } & ScriptOutcome>;
};

export function openContext(options: {
  bootstrap?: string;
  initial?: unknown;
  workerUrl?: URL;
  onRequest(operation: string, value: unknown, signal: AbortSignal): Promise<unknown>;
  onUpdates?(send: (value: unknown) => Promise<void>, signal: AbortSignal): Promise<void>;
  /** The runner fills in set; call it when the game pauses or resumes to freeze or restart guest timers. */
  pause?: { set?: (paused: boolean) => void };
  cpuSliceMs?: number;
}): Promise<ScriptContext>;
