// Antigravity's quota, from `agy -p /usage --output-format json`: no model prompt, agy's own sign-in.
// Each run gets a throwaway folder, auto-update off, and browser launchers that fail, so a check never opens a
// sign-in page, and a bounded time and output.
import { execFile } from "node:child_process";
import { chmod, mkdtemp, rm, writeFile } from "node:fs/promises";
import { homedir, tmpdir } from "node:os";
import path from "node:path";

type Window = { label: string; kind: "five-hour" | "daily" | "weekly"; usedPercent: number; resetsAt: string | null };
export type Usage =
  | { status: "ok"; accountEmail: null; planLabel: null; windows: Window[] }
  | { status: "not_installed" }
  | { status: "unauthenticated" }
  | { status: "error"; accountEmail: null; planLabel: null; message: string };

const RUN_TIMEOUT_MS = 30_000;
const MAX_OUTPUT_BYTES = 1024 * 1024;
const KEEP_OK_MS = 60_000;
const KEEP_FAILED_MS = 10_000;

// Shortest first, as BB lists other providers' windows.
const WINDOWS: Record<string, { label: string; kind: Window["kind"] }> = {
  "5h": { label: "5-hour", kind: "five-hour" },
  daily: { label: "daily", kind: "daily" },
  weekly: { label: "weekly", kind: "weekly" },
};
const ORDER = Object.keys(WINDOWS);

const SIGN_IN = /not (?:signed|logged) in|sign[ -]?in|log[ -]?in|unauthenticated|unauthori[sz]ed|oauth|credentials?/iu;

const error = (message: string): Usage => ({ status: "error", accountEmail: null, planLabel: null, message });

/** "Gemini Models" is "Gemini", "Claude and GPT models" is "Claude & GPT". */
function groupName(name: unknown) {
  return typeof name === "string" ? name.replace(/\s+models?$/iu, "").replace(/\s+and\s+/iu, " & ").trim() : "";
}

export function parseUsage(stdout: string): Usage {
  let report: { status?: unknown; response?: unknown; command?: { data?: { groups?: unknown } } };
  try {
    report = JSON.parse(stdout);
  } catch {
    return error("Antigravity's usage report could not be read.");
  }
  const groups = report?.command?.data?.groups;
  if (report?.status !== "SUCCESS" || !Array.isArray(groups))
    return typeof report?.response === "string" && SIGN_IN.test(report.response)
      ? { status: "unauthenticated" }
      : error("Antigravity did not report its usage.");
  const windows: Window[] = [];
  for (const group of groups) {
    const name = groupName(group?.name);
    const buckets = Array.isArray(group?.buckets) ? group.buckets : [];
    for (const bucket of [...buckets].sort((a, b) => ORDER.indexOf(a?.window) - ORDER.indexOf(b?.window))) {
      const window = WINDOWS[bucket?.window];
      const remaining = bucket?.remaining_fraction;
      if (!window || bucket.disabled === true || typeof remaining !== "number" || !Number.isFinite(remaining)) continue;
      const resets = typeof bucket.reset_time === "string" ? Date.parse(bucket.reset_time) : NaN;
      windows.push({
        label: [name, window.label].filter(Boolean).join(" "),
        kind: window.kind,
        usedPercent: Math.round((1 - Math.min(1, Math.max(0, remaining))) * 1000) / 10,
        resetsAt: Number.isNaN(resets) ? null : new Date(resets).toISOString(),
      });
    }
  }
  return windows.length ? { status: "ok", accountEmail: null, planLabel: null, windows } : error("Antigravity reported no limits for this account.");
}

function run(command: string, cwd: string, env: NodeJS.ProcessEnv) {
  return new Promise<{ missing: boolean; code: number | null; stdout: string; stderr: string }>((resolve) =>
    execFile(command, ["-p", "/usage", "--output-format", "json"],
      { cwd, env, timeout: RUN_TIMEOUT_MS, maxBuffer: MAX_OUTPUT_BYTES, windowsHide: true },
      (failure, stdout, stderr) => {
        const code = (failure as NodeJS.ErrnoException | null)?.code;
        resolve({ missing: code === "ENOENT", code: failure ? typeof code === "number" ? code : null : 0, stdout: String(stdout ?? ""), stderr: String(stderr ?? "") });
      }));
}

async function readUsage(): Promise<Usage> {
  const dir = await mkdtemp(path.join(tmpdir(), "tma-antigravity-usage-"));
  try {
    for (const name of ["open", "xdg-open"]) {
      await writeFile(path.join(dir, name), "#!/bin/sh\nexit 1\n");
      await chmod(path.join(dir, name), 0o755);
    }
    const env = {
      ...process.env,
      PATH: [dir, process.env.PATH ?? ""].filter(Boolean).join(path.delimiter),
      BROWSER: path.join(dir, "open"),
      // agy only reads lowercase "true".
      AGY_CLI_DISABLE_AUTO_UPDATE: "true",
    };
    // PATH first, then where Google's installer puts it.
    for (const command of ["agy", path.join(homedir(), ".local", "bin", "agy")]) {
      const result = await run(command, dir, env);
      if (result.missing) continue;
      if (result.stdout.trim()) {
        const usage = parseUsage(result.stdout);
        if (usage.status !== "error" || result.code === 0) return usage;
      }
      if (SIGN_IN.test(result.stderr)) return { status: "unauthenticated" };
      return error(result.code === null ? "Antigravity took too long to report its usage." : "Antigravity could not report its usage.");
    }
    return { status: "not_installed" };
  } finally {
    await rm(dir, { recursive: true, force: true }).catch(() => undefined);
  }
}

let last: { until: number; usage: Promise<Usage> } | undefined;

/** One check at a time, kept a minute, or a few seconds after a failure. */
export function usage(): Promise<Usage> {
  if (!last || Date.now() > last.until) {
    const check = { until: Infinity, usage: readUsage().catch((failure: unknown) => error(failure instanceof Error ? failure.message : String(failure))) };
    void check.usage.then((result) => { check.until = Date.now() + (result.status === "ok" ? KEEP_OK_MS : KEEP_FAILED_MS); });
    last = check;
  }
  return last.usage;
}
