#!/usr/bin/env node
// Starts, shares and stops the BB that Too Many Agents bundles. It runs on the bundled Node, from the
// extracted runtime folder it sits in. Node runs it as written, so only type annotations it can strip are used.
//
//   node supervisor.ts ensure <home> [lease]   Make BB run for <home>, then print {"url","daemon","bb","runtime"} or {"error"}.
//   node supervisor.ts run <home>              The one process that owns <home>'s BB until it stops.
//   node supervisor.ts status <home>           Print what <home>'s supervisor says about itself, or null.
//
// Callers hold <home>/server/ensure.lock while `ensure` runs, so two games never start BB at once.
//
// <home>/bb-data is BB's data. <home>/bin/bb is BB's CLI for this BB, for a terminal. <home>/server holds this
// script's own files:
//   games/<lease>   one per open game, rewritten every few seconds while it is open
//   keep-running    present when BB should outlive the games
//   ports.json      the ports BB uses, kept so its address stays the same
//   data.json       the newest BB that has opened bb-data
import { execFile, spawn, type ChildProcess } from "node:child_process";
import { createHash } from "node:crypto";
import { closeSync, openSync } from "node:fs";
import { chmod, mkdir, readdir, readFile, rename, rm, stat, writeFile } from "node:fs/promises";
import net from "node:net";
import { homedir } from "node:os";
import { dirname, isAbsolute, join, relative, resolve } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";

const RUNTIME = dirname(fileURLToPath(import.meta.url));
const BB_APP = join(RUNTIME, "node_modules", "bb-app", "dist", "bb-app.js");
const HOST = "127.0.0.1";
// The player's BB asks for these first, so its address is the same on every computer. BB's own default is
// 38886; staying off it keeps the BB desktop app from adopting this server as its own.
const PLAYER_HOME = join(homedir(), ".too-many-agents");
const PLAYER_PORTS: Ports = { server: 38990, daemon: 38991 };
const TICK_MS = 2_000;
// A game rewrites its lease every 5 seconds.
const LEASE_MS = 20_000;
// How long BB waits for a game to come back, such as one restarting, before it stops.
const GRACE_MS = 30_000;
const START_MS = 90_000;
const STOP_MS = 30_000;

type Ports = { server: number; daemon: number };
/** What a supervisor says about itself on its socket. */
type Status = { pid: number; runtime: string; bb: string; url: string; daemon: number; ready: boolean; stopping: boolean; error: string };
type Reply = { url: string; daemon: number; bb: string; runtime: string } | { error: string };
type Say = (message: string) => void;

async function bbVersion(): Promise<string> {
  return JSON.parse(await readFile(join(RUNTIME, "node_modules", "bb-app", "package.json"), "utf8")).version;
}

/** Negative when a is older than b. Versions that aren't plain x.y.z never compare as older. */
function compareVersions(a: string, b: string): number {
  const parts = (version: string) => /^\d+\.\d+\.\d+$/.test(version) ? version.split(".").map(Number) : null;
  const left = parts(a), right = parts(b);
  if (!left || !right) return a === b ? 0 : 1;
  for (let i = 0; i < 3; i++) if (left[i] !== right[i]) return left[i] - right[i];
  return 0;
}

async function readJson(file: string): Promise<any> {
  try { return JSON.parse(await readFile(file, "utf8")); }
  catch { return null; }
}

async function writeJson(file: string, data: unknown): Promise<void> {
  await writeFile(`${file}.tmp`, JSON.stringify(data, null, 2) + "\n");
  await rename(`${file}.tmp`, file);
}

/** Open games, by lease name. A game that crashed never removed its lease, so long-stale ones are cleared. A
 * lease dated well into the future was written while the clock was wrong, and is as stale. */
async function liveLeases(dir: string): Promise<string[]> {
  const live: string[] = [];
  for (const name of await readdir(join(dir, "games")).catch(() => [])) {
    const file = join(dir, "games", name);
    const age = Date.now() - ((await stat(file).catch(() => null))?.mtimeMs ?? Date.now());
    if (Math.abs(age) < LEASE_MS) live.push(name);
    else if (Math.abs(age) > 30 * LEASE_MS) await rm(file, { force: true, recursive: true }).catch(() => {});
  }
  return live;
}

// The supervisor listens on a socket inside <home>/server. Only a live supervisor answers it, so it is both
// the proof that one is running and the way to ask it things. Unix socket paths are short, so both sides
// work from that folder and use a relative name; Windows has no socket files and uses a named pipe.
function socketPath(dir: string): string {
  return process.platform === "win32"
    ? `\\\\.\\pipe\\too-many-agents-bb-${createHash("sha256").update(resolve(dir).toLowerCase()).digest("hex").slice(0, 16)}`
    : "supervisor.sock";
}

/** One question to the supervisor; null when none is running. */
function ask(dir: string, op: "status" | "stop"): Promise<Status | null> {
  return new Promise((done) => {
    const socket = net.connect(socketPath(dir));
    let reply = "";
    socket.setTimeout(5_000, () => socket.destroy());
    socket.on("connect", () => socket.write(JSON.stringify({ op }) + "\n"));
    socket.on("data", (chunk) => { reply += chunk; });
    socket.on("error", () => done(null));
    socket.on("close", () => {
      try { done(JSON.parse(reply)); }
      catch { done(null); }
    });
  });
}

async function healthy(url: string): Promise<boolean> {
  try {
    const reply = await fetch(`${url}/health`, { signal: AbortSignal.timeout(2_000) });
    return reply.ok && (await reply.json()).ok === true;
  } catch { return false; }
}

/** Whether something accepts connections on a port. */
function listening(port: number): Promise<boolean> {
  return new Promise((done) => {
    const socket = net.connect(port, HOST);
    socket.setTimeout(1_000, () => socket.destroy());
    socket.once("connect", () => { socket.destroy(); done(true); });
    socket.once("error", () => done(false));
    socket.once("close", () => done(false));
  });
}

/** Every process on this computer, as [pid, command line]. */
async function processes(): Promise<[number, string][]> {
  if (process.platform === "linux") {
    // Read from the kernel, since a small Linux has no ps.
    const found: [number, string][] = [];
    for (const name of await readdir("/proc")) {
      if (!/^\d+$/.test(name)) continue;
      const command = (await readFile(`/proc/${name}/cmdline`, "utf8").catch(() => "")).replaceAll("\0", " ").trim();
      if (command) found.push([Number(name), command]);
    }
    return found;
  }
  const [command, args] = process.platform === "win32"
    ? [join(process.env.SystemRoot ?? "C:\\Windows", "System32", "WindowsPowerShell", "v1.0", "powershell.exe"),
        ["-NoProfile", "-NonInteractive", "-Command", "[Console]::OutputEncoding = [Text.Encoding]::UTF8; "
          + "Get-CimInstance Win32_Process | ForEach-Object { \"$($_.ProcessId) $($_.CommandLine)\" }"]]
    : ["ps", ["-axww", "-o", "pid=,command="]];
  const listing = promisify(execFile)(command, args, { maxBuffer: 64 * 1024 * 1024, timeout: 15_000, windowsHide: true });
  // PowerShell waits on an open input.
  listing.child.stdin?.end();
  const { stdout } = await listing;
  return stdout.split(/\r?\n/).flatMap((line): [number, string][] => {
    const match = line.trim().match(/^(\d+)\s+(.*)$/);
    return match ? [[Number(match[1]), match[2]]] : [];
  });
}

/**
 * Ends what an earlier BB of this home left running. A BB that was killed rather than stopped leaves its host
 * daemon behind, holding the lock the next one needs. Only BB's own server-side processes started from this
 * home's runtimes match, so no other BB on the computer is touched.
 */
async function endLeftovers(say: Say): Promise<void> {
  const windows = process.platform === "win32";
  const normal = (text: string) => windows ? text.toLowerCase().replaceAll("/", "\\") : text;
  const runtimes = normal(dirname(RUNTIME) + (windows ? "\\" : "/"));
  const parts = ["dist/bb-app.js", "bb-app/server/", "bb-app/host-daemon/"].map(normal);
  const listed = () => processes().catch((failure): [number, string][] => { say(`Could not list processes: ${failure.message}`); return []; });
  const leftovers = async () => (await listed())
    .filter(([pid, command]) => pid !== process.pid && normal(command).includes(runtimes) && parts.some((part) => normal(command).includes(part)))
    .map(([pid]) => pid);
  const found = await leftovers();
  if (!found.length) return;
  say(`Ending processes an earlier BB left running: ${found.join(" ")}`);
  for (const pid of found) try { process.kill(pid); } catch { /* It ended by itself. */ }
  for (let waited = 0; waited < 5_000 && (await leftovers()).length; waited += 250) await sleep(250);
  for (const pid of await leftovers()) try { process.kill(pid, "SIGKILL"); } catch { /* It ended by itself. */ }
}

function portFree(port: number): Promise<boolean> {
  return new Promise((done) => {
    const probe = net.createServer();
    probe.once("error", () => done(false));
    probe.listen(port, HOST, () => probe.close(() => done(true)));
  });
}

function freePort(): Promise<number> {
  return new Promise((done, failed) => {
    const probe = net.createServer();
    probe.once("error", failed);
    probe.listen(0, HOST, () => {
      const { port } = probe.address() as net.AddressInfo;
      probe.close(() => done(port));
    });
  });
}

/**
 * The ports this home's BB keeps, chosen the first time and saved, so its address stays the same. If something
 * else holds one right now, BB borrows a free port for this run only.
 */
async function choosePorts(home: string, dir: string): Promise<Ports> {
  let saved = await readJson(join(dir, "ports.json"));
  if (!Number.isInteger(saved?.server) || !Number.isInteger(saved?.daemon)) {
    const player = home === PLAYER_HOME && await portFree(PLAYER_PORTS.server) && await portFree(PLAYER_PORTS.daemon);
    saved = player ? PLAYER_PORTS : { server: await freePort(), daemon: await freePort() };
    await writeJson(join(dir, "ports.json"), saved);
  }
  return {
    server: await portFree(saved.server) ? saved.server : await freePort(),
    daemon: await portFree(saved.daemon) ? saved.daemon : await freePort(),
  };
}

function bbEnvironment() {
  const env = { ...process.env };
  // A game launched from a BB thread, or from the BB desktop app's runtime, must not steer this BB.
  for (const key of Object.keys(env)) if (key.startsWith("BB_") || key === "ELECTRON_RUN_AS_NODE") delete env[key];
  // The player never agreed to BB's usage telemetry, so this BB sends none.
  env.BB_TELEMETRY = "false";
  return env;
}

/**
 * <home>/bin/bb: BB's CLI for this home's BB. Left to itself, BB's CLI reads the settings in ~/.bb and talks to the
 * BB at BB's default address, which is a BB the player installed. It is rewritten at every start, since the
 * runtime and the ports can change.
 */
async function writeCommand(home: string, url: string, daemon: number): Promise<void> {
  const cli = join(RUNTIME, "node_modules", "bb-app", "dist", "bb.js");
  await mkdir(join(home, "bin"), { recursive: true });
  // A caller inside some BB thread carries that BB's context, which must not reach this one.
  if (process.platform === "win32") {
    // cmd reads this file in the console's code page, which mangles a home outside it, such as a user name
    // with an accent. So paths are written from the file's own folder, which cmd knows exactly.
    const bin = join(home, "bin");
    const local = (path: string) => {
      const there = relative(bin, path).replaceAll("%", "%%");
      return isAbsolute(there) ? there : `%~dp0${there}`;
    };
    await writeFile(join(bin, "bb.cmd"), ["@echo off", "setlocal",
      "for /f \"delims==\" %%v in ('set BB_ 2^>nul') do set \"%%v=\"",
      `set "BB_SERVER_URL=${url}"`, `set "BB_HOST_DAEMON_PORT=${daemon}"`, `set "BB_DATA_DIR=${local(join(home, "bb-data"))}"`,
      `"${local(process.execPath)}" "${local(cli)}" %*`, ""].join("\r\n"));
    return;
  }
  const quote = (text: string) => `'${text.replaceAll("'", "'\\''")}'`;
  const file = join(home, "bin", "bb");
  await writeFile(file, ["#!/bin/sh", "# Written by Too Many Agents each time its BB starts.",
    "for name in $(env | sed -n 's/^\\(BB_[A-Za-z0-9_]*\\)=.*/\\1/p'); do unset \"$name\"; done",
    `export BB_SERVER_URL=${quote(url)} BB_HOST_DAEMON_PORT=${daemon} BB_DATA_DIR=${quote(join(home, "bb-data"))}`,
    `exec ${quote(process.execPath)} ${quote(cli)} "$@"`, ""].join("\n"));
  await chmod(file, 0o755);
}

async function run(home: string): Promise<void> {
  const dir = join(home, "server");
  const data = join(home, "bb-data");
  await mkdir(join(dir, "games"), { recursive: true });
  process.chdir(dir);
  const say: Say = (message) => console.log(`${new Date().toISOString()} ${message}`);
  const version = await bbVersion();
  const state: Status = { pid: process.pid, runtime: RUNTIME, bb: version, url: "", daemon: 0, ready: false, stopping: false, error: "" };
  let stopping = false;

  if (await ask(dir, "status")) return; // Another supervisor already owns this home.
  if (process.platform !== "win32") await rm(socketPath(dir), { force: true });
  const control = net.createServer((socket) => {
    socket.on("error", () => {});
    socket.once("data", (chunk) => {
      let op = "";
      try { op = JSON.parse(String(chunk)).op; } catch { /* Answer with the status. */ }
      if (op === "stop") stopping = true;
      socket.end(JSON.stringify(state) + "\n");
    });
  });
  try {
    await new Promise<void>((bound, failed) => control.once("error", failed).listen(socketPath(dir), bound));
  } catch {
    return; // Another supervisor took the socket first.
  }
  // A supervisor started in the same instant may have replaced the socket. Whoever answers on it now owns BB.
  await sleep(300 + Math.random() * 300);
  if ((await ask(dir, "status"))?.pid !== process.pid) process.exit(0);

  let launcher: ChildProcess | null = null;
  // A launcher that was killed has a signal and no exit code.
  const ended = (child: ChildProcess) => child.exitCode !== null || child.signalCode !== null || child.pid === undefined;
  /** Stops BB's launcher if it still runs, by BB's own stop command first. */
  const stopLauncher = async () => {
    const child = launcher;
    if (!child || ended(child)) return;
    say("Stopping BB");
    const exited = new Promise((done) => child.once("exit", done));
    const gone = (ms: number) => Promise.race([exited.then(() => true), sleep(ms).then(() => false)]);
    if (process.platform === "win32") {
      // Windows can only end a process outright, and ending the launcher alone would orphan BB's server and daemon.
      const taskkill = join(process.env.SystemRoot ?? "C:\\Windows", "System32", "taskkill.exe");
      // Without taskkill the launcher is still ended. Node ends what it started along with it, unless that was
      // started detached, and endLeftovers then finds any of BB's own processes left by their command lines.
      const fallBack = () => { if (!ended(child)) child.kill(); };
      spawn(taskkill, ["/PID", String(child.pid), "/T", "/F"], { stdio: "ignore", windowsHide: true })
        .on("error", fallBack).on("exit", (code) => { if (code !== 0) fallBack(); });
      await gone(STOP_MS);
      return;
    }
    const stop = spawn(process.execPath, [BB_APP, "stop", "--data-dir", data], { env: bbEnvironment(), stdio: "ignore" });
    const stopped = new Promise((done) => stop.once("exit", done).once("error", done));
    if (!await gone(STOP_MS / 3)) {
      child.kill();
      if (!await gone(STOP_MS / 3)) {
        child.kill("SIGKILL");
        await gone(STOP_MS / 3);
      }
    }
    // The stop command is a BB process of this runtime too. It goes before leftovers are looked for.
    await Promise.race([stopped, sleep(2_000)]);
  };
  /** Every way out: BB and anything its launcher left are gone before this process is. */
  const finish = async (error?: string): Promise<never> => {
    state.ready = false;
    state.stopping = true;
    if (error) {
      state.error = error;
      say(error);
    }
    await stopLauncher();
    await endLeftovers(say);
    // Whoever is waiting in `ensure` reads the reason before this process goes.
    if (error) await sleep(3 * TICK_MS);
    control.close();
    if (process.platform !== "win32") await rm(socketPath(dir), { force: true });
    process.exit(error ? 1 : 0);
  };
  for (const signal of ["SIGINT", "SIGTERM", "SIGHUP"]) process.on(signal, () => { stopping = true; });

  // Whatever goes wrong in here, BB goes down with its supervisor instead of running on unowned.
  const serve = async (): Promise<void> => {
    const opened = await readJson(join(dir, "data.json"));
    if (opened?.bb && compareVersions(version, opened.bb) < 0)
      return finish(`This computer's agents were last used with a newer Too Many Agents, which brought BB ${opened.bb}. Update the mod in this Minecraft installation.`);
    await writeJson(join(dir, "data.json"), { bb: version });

    await endLeftovers(say);
    const ports = await choosePorts(home, dir);
    state.url = `http://${HOST}:${ports.server}`;
    state.daemon = ports.daemon;
    await rename(join(dir, "bb.log"), join(dir, "bb.previous.log")).catch(() => {});
    const log = openSync(join(dir, "bb.log"), "a");
    say(`Starting BB ${version} at ${state.url}`);
    const child = launcher = spawn(process.execPath, [BB_APP, "--data-dir", data, "--server-port", String(ports.server),
      "--host-daemon-port", String(ports.daemon), "--no-in-app-updates"],
      { cwd: home, env: bbEnvironment(), stdio: ["ignore", log, log], windowsHide: true });
    closeSync(log);
    child.once("error", () => {});

    // BB is up once its server answers and its host daemon, which runs the agents, is listening.
    const deadline = Date.now() + START_MS;
    while (!(await healthy(state.url) && await listening(ports.daemon))) {
      if (ended(child))
        return finish(`BB could not start. Its log is ${join(dir, "bb.log")}.`);
      if (stopping) return finish();
      if (Date.now() > deadline) return finish(`BB did not start within ${START_MS / 1000} seconds. Its log is ${join(dir, "bb.log")}.`);
      await sleep(250);
    }
    await writeCommand(home, state.url, ports.daemon).catch((failure) => say(`Could not write ${join(home, "bin", "bb")}: ${failure.message}`));
    state.ready = true;
    say("BB is ready");

    let lastTick = Date.now(), lastGame = Date.now();
    while (!stopping) {
      await sleep(TICK_MS);
      if (ended(child)) return finish("BB stopped unexpectedly.");
      const now = Date.now();
      // After the computer sleeps every lease looks old, so give the games a moment to rewrite theirs.
      if (now - lastTick > 3 * TICK_MS || (await liveLeases(dir)).length) lastGame = now;
      lastTick = now;
      if (now - lastGame > GRACE_MS && !await stat(join(dir, "keep-running")).catch(() => null)) {
        say("No game is open");
        break;
      }
    }
    return finish();
  };
  await serve().catch((failure) => finish(`BB's supervisor failed: ${failure?.message ?? failure}`));
}

/** Removes the runtimes other versions of the mod left in this home. */
async function pruneRuntimes(): Promise<void> {
  const parent = dirname(RUNTIME);
  for (const name of await readdir(parent).catch(() => [])) {
    const path = join(parent, name);
    if (path === RUNTIME) continue;
    let gone = path;
    if (name.startsWith("extract-")) {
      // A folder being extracted belongs to a game that is starting. An old one was abandoned.
      if (Date.now() - ((await stat(path).catch(() => null))?.mtimeMs ?? 0) < 3_600_000) continue;
    } else {
      // Renamed first, so a runtime is never left half removed under its own name. Windows refuses to rename
      // one that is still in use, and it stays.
      gone = join(parent, `extract-${process.pid}-${name}`);
      if (!await rename(path, gone).then(() => true, () => false)) continue;
    }
    await rm(gone, { recursive: true, force: true }).catch(() => {});
  }
}

async function ensure(home: string, lease: string): Promise<Reply> {
  const dir = join(home, "server");
  await mkdir(join(dir, "games"), { recursive: true });
  process.chdir(dir);
  const version = await bbVersion();
  let status = await ask(dir, "status");
  // A supervisor on its way out, stopping or still saying why it failed, is gone before another starts.
  for (const deadline = Date.now() + STOP_MS + 10_000; status && (status.stopping || status.error) && Date.now() < deadline;
    status = await ask(dir, "status")) await sleep(250);

  // BB is running from another copy of the runtime, which another version of the mod brought.
  if (status && status.runtime !== RUNTIME) {
    const order = compareVersions(version, status.bb);
    if (order < 0)
      return { error: `A newer Too Many Agents is running BB ${status.bb} on this computer. Update the mod in this Minecraft installation.` };
    const shared = (await liveLeases(dir)).some((name) => name !== lease);
    if (shared && order > 0)
      return { error: "Another open Minecraft is using an older Too Many Agents. Close it, then try again." };
    // The same BB serves both while another game is open. Otherwise this runtime takes over.
    if (!shared) {
      await ask(dir, "stop");
      const deadline = Date.now() + STOP_MS + 10_000;
      while (await ask(dir, "status")) {
        if (Date.now() > deadline) return { error: "The BB already running did not stop. Restart the computer, then try again." };
        await sleep(250);
      }
      status = null;
    }
  }

  if (!status) {
    const log = openSync(join(dir, "supervisor.log"), "a");
    spawn(process.execPath, [fileURLToPath(import.meta.url), "run", home],
      { cwd: dir, detached: true, stdio: ["ignore", log, log], windowsHide: true }).unref();
    closeSync(log);
  }

  const deadline = Date.now() + START_MS + 15_000;
  let seen = false;
  while (Date.now() < deadline) {
    status = await ask(dir, "status");
    if (status?.error) return { error: status.error };
    if (status?.ready) {
      // Another open game may be running BB's CLI from a runtime of its own.
      if (status.runtime === RUNTIME && !(await liveLeases(dir)).some((name) => name !== lease)) await pruneRuntimes();
      return { url: status.url, daemon: status.daemon, bb: status.bb, runtime: status.runtime };
    }
    if (status) seen = true;
    else if (seen) return { error: `BB could not start. Its log is ${join(dir, "bb.log")}.` };
    await sleep(250);
  }
  return { error: `BB did not start. Its log is ${join(dir, "supervisor.log")}.` };
}

const [command, home, lease] = process.argv.slice(2);
if (command === "run" && home) {
  await run(resolve(home));
} else if (command === "ensure" && home) {
  const result = await ensure(resolve(home), lease ?? "").catch((failure): Reply => ({ error: `BB could not start: ${failure.message}` }));
  console.log(JSON.stringify(result));
  process.exit("error" in result ? 1 : 0);
} else if (command === "status" && home) {
  process.chdir(join(resolve(home), "server"));
  console.log(JSON.stringify(await ask(join(resolve(home), "server"), "status")));
} else {
  console.error("Usage: node supervisor.ts ensure <home> [lease] | run <home> | status <home>");
  process.exit(2);
}
