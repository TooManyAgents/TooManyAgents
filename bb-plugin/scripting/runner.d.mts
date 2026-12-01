type ScriptOutcome = {
  requests: number; completedRequests: number; elapsedMs: number; logs: string[];
  pending: string[];
};

export type ScriptContext = {
  /** Aborted when the context ends, with the reason. */
  signal: AbortSignal;
  /** Resolves with the reason once the worker is gone. */
  ended: Promise<Error>;
  readonly running: boolean;
  readonly closed: Error | undefined;
  close(error?: Error): void;
  /** What the running script has logged so far. */
  readonly logs: string[];
  /** Rejects with the script's error and its outcome; a context that ended adds outstandingRequests. */
  run(options: { source: string; modules?: Record<string, string>; dir?: string; args?: unknown; maxOutputBytes?: number; tailLogs?: boolean }): Promise<{ value: unknown } & ScriptOutcome>;
  /** Runs a short read-only snippet beside the running script, which stands still meanwhile. */
  look(options: { source: string; timeoutMs?: number }): Promise<{ value: unknown; logs: string[] }>;
};

export function openContext(options: {
  /** Trusted code every context loads first, ahead of its script when a spare worker has it ready. */
  library?: string;
  /** The game's tables as JSON, loaded with the library; a spare worker is kept per game. */
  data?: string;
  /** Sets the context up from initial, once the library has loaded. */
  bootstrap?: string;
  initial?: unknown;
  workerUrl?: URL;
  onRequest(operation: string, value: unknown, signal: AbortSignal): Promise<unknown>;
  onUpdates?(send: (value: unknown) => Promise<void>, signal: AbortSignal): Promise<void>;
  /** Which game ticks the waiting guest needs to see, whenever that changes. */
  onCadence?(cadence: { wakeTick: number; listening: boolean }): void;
  /** The runner fills in set; call it when the game pauses or resumes to freeze or restart guest timers. */
  pause?: { set?: (paused: boolean) => void };
  cpuSliceMs?: number;
}): Promise<ScriptContext>;

/** Ends the spare worker, when the plugin stops. */
export function closeSpare(): void;
