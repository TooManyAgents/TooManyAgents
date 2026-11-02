export function runScript(options: {
  source: string;
  bootstrap?: string;
  initial?: unknown;
  workerUrl?: URL;
  onRequest(operation: string, value: unknown, signal: AbortSignal): Promise<unknown>;
  onUpdates?(send: (value: unknown) => Promise<void>, signal: AbortSignal): Promise<void>;
  /** Aborting it ends the script; the caller owns the deadline. */
  signal?: AbortSignal;
  /** The runner fills in set; call it when the game pauses or resumes to freeze or restart guest timers. */
  pause?: { set?: (paused: boolean) => void };
  cpuSliceMs?: number;
  maxOutputBytes?: number;
}): Promise<{ value: unknown; requests: number; completedRequests: number; updates: number; elapsedMs: number; logs: string[] }>;
