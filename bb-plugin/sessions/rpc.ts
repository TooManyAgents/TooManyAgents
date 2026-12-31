import { createInterface } from "node:readline";
import { experimental_spawnHostProcess as spawn } from "@get-bb/plugin-sdk/process";

export type Request = <T>(method: string, params: object) => Promise<T>;
export interface Message { id?: number | string; method?: string; params?: unknown; result?: unknown; error?: { code: number; message: string } }
type Program = { name: string; command: string; args: string[]; env: Record<string, string> };

export class NotInstalled extends Error {}
export class Refused extends Error {
  readonly code: number;
  constructor({ code, message }: { code: number; message: string }) {
    super(message);
    this.code = code;
  }
}

/** Starts a program that speaks JSON-RPC over its input and output, a message a line, and stops it once run is done. heard: what it says unasked. */
export async function connect<T>({ name, command, args, env }: Program, signal: AbortSignal,
  run: (request: Request, notify: (method: string) => void) => Promise<T>, heard?: (message: Message) => void): Promise<T> {
  const child = spawn(command, args, { env: { ...process.env, ...env }, signal });
  const waiting = new Map<number | string, { resolve(value: unknown): void; reject(error: Error): void }>();
  const gone = new Promise<never>((_, reject) => {
    child.on("error", (error: NodeJS.ErrnoException) => reject(error.code === "ENOENT" ? new NotInstalled(`${name} isn't installed.`) : error));
    child.on("exit", () => reject(new Error(`${name} stopped before it answered.`)));
  });
  // Whoever still waits hears of it below.
  gone.catch(() => undefined);
  child.stdin.on("error", () => undefined);
  child.stderr.resume();
  const write = (message: Message) => child.stdin.write(`${JSON.stringify({ jsonrpc: "2.0", ...message })}\n`);
  createInterface({ input: child.stdout }).on("line", (line) => {
    let message: Message;
    // Some programs also print notices there.
    try { message = JSON.parse(line); } catch { return; }
    if (message.method !== undefined) {
      if (message.id !== undefined) write({ id: message.id, error: { code: -32601, message: "Not supported" } });
      else heard?.(message);
      return;
    }
    const asked = waiting.get(message.id!);
    waiting.delete(message.id!);
    if (message.error) asked?.reject(new Refused(message.error)); else asked?.resolve(message.result);
  });
  let last = 0;
  const request: Request = (method, params) => Promise.race([gone, new Promise<never>((resolve, reject) => {
    waiting.set(++last, { resolve: resolve as (value: unknown) => void, reject });
    write({ id: last, method, params });
  })]);
  try {
    return await run(request, (method) => write({ method }));
  } finally {
    child.stdin.end();
    child.kill();
  }
}
