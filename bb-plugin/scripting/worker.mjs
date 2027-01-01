import { posix } from 'node:path';
import { parentPort, workerData } from 'node:worker_threads';
import { getQuickJS } from 'quickjs-emscripten';

// One body's script context, for one script. It loads the library and its game's tables as soon as it starts, then
// waits to be set up for its script, so it can be started before the script needs it.
const { library, data } = workerData;
// The agent's CPU slice, from the set-up message.
let cpuSliceMs = 1000;
let initialized = false;
// While this thread's event loop has nothing to wait on, Node blocks it until every V8 background task in the process
// is done. A background compile can itself be waiting for this thread to collect garbage, and then neither moves and
// no worker in BB can start again. The timer keeps the loop waiting through the await; the listener below takes over.
const loading = setInterval(() => {}, 60_000);
const quickjs = await getQuickJS();
clearInterval(loading);
const runtime = quickjs.newRuntime();
runtime.setMemoryLimit(64 * 1024 * 1024);
runtime.setMaxStackSize(512 * 1024);
const vm = runtime.newContext();
// A script imports only the agent's own files, read for it before it starts: by their path in its working folder,
// relative to the importing file, and to the folder the script is in for the script itself.
let modules = {}, scriptDir = '.';
runtime.setModuleLoader(name => {
  if (Object.hasOwn(modules, name)) return modules[name];
  if (name.startsWith('package:')) throw new Error(`There are no packages to import ${name.slice(8)} from: import your own files by a relative path, like './lib.js'`);
  throw new Error(`Can't import ${name}: it isn't a file in your working folder (files are read before the script starts, so one this script wrote can be imported only from your next script), or the import doesn't name it as a quoted relative path, like './lib.js'`);
}, (base, requested) => {
  if (!/^\.{1,2}\//.test(requested)) return `package:${requested}`;
  return posix.normalize(posix.join(Object.hasOwn(modules, base) ? posix.dirname(base) : scriptDir, requested));
});
// Each slice is measured in this thread's CPU time, so a busy machine doesn't cut
// a script short. CPU time never exceeds wall time, so the clock is only read
// once the slice has passed on the wall clock.
const threadCpuMs = process.threadCpuUsage
  ? () => { const { user, system } = process.threadCpuUsage(); return (user + system) / 1000; }
  : () => performance.now();
let wallDeadline = 0, cpuDeadline = 0;
// Building the bot and applying state frames is our work, not the agent's: it gets
// a longer slice and its own error. Agent event listeners run inside a frame and
// share its slice, but an interrupt in them is still the agent's CpuLimit.
const stateSliceMs = 5000;
let loadingState = false;
function startSlice(ms) {
  wallDeadline = performance.now() + ms;
  cpuDeadline = threadCpuMs() + ms;
}
runtime.setInterruptHandler(() => performance.now() > wallDeadline && threadCpuMs() > cpuDeadline);
const clock = vm.newFunction('__mcNow', () => vm.newNumber(performance.now()));
vm.setProp(vm.global, '__mcNow', clock);
clock.dispose();
// Decoding base64 in the guest takes many times as long, and chunks arrive as megabytes of it.
const bytes = vm.newFunction('__mcBytes', text => vm.newArrayBuffer(new Uint8Array(Buffer.from(vm.getString(text), 'base64')).buffer));
vm.setProp(vm.global, '__mcBytes', bytes);
bytes.dispose();
const pending = new Map();
let nextId = 0;
let updateHandler, cadenceHandle;
let reportedCadence = '';
let nextUpdate = 1;
let ended = false;
let scheduled = false;
// The script now running, if any.
let current = null;
// A look: a short snippet run beside the script, in its context, to read what the script sees. While it runs the
// script stands still (its timers, frames and replies wait), so every request made is the look's, and only reads pass.
let look = null;
const LOOK_READS = new Set(['camera', 'findPath', 'diff', 'schematic', 'readFile']);
const timers = new Map();
let nextTimer = 0;
// Guest timers stand still while the game is paused, like the world they wait on.
let paused = false;

function armTimer(id, timer, delay) {
  timer.remaining = delay;
  if (paused) return;
  timer.due = performance.now() + delay;
  timer.host = setTimeout(() => fireTimer(id), delay);
}

function clearGuestTimer(id) {
  const timer = timers.get(id);
  if (!timer) return;
  clearTimeout(timer.host);
  timer.callback.dispose();
  for (const arg of timer.args) arg.dispose();
  timers.delete(id);
}

function fireTimer(id) {
  const timer = timers.get(id);
  if (ended || !timer) return;
  // The script's own timers wait for a look to end.
  if (look && id <= look.timerFloor) { timer.late = true; return; }
  startSlice(cpuSliceMs);
  let failure;
  // A callback may clear its own timer. Keep its active handles alive until
  // callFunction returns, independently of the timer's retained handles.
  const callback = timer.callback.dup();
  const args = timer.args.map(arg => arg.dup());
  try {
    const result = vm.callFunction(callback, vm.undefined, ...args);
    if (result.error) {
      failure = { message: guestError(result.error), fatal: interrupted(result.error) };
      result.error.dispose();
    } else result.value.dispose();
  } catch (error) { failure = { message: String(error.message ?? error), fatal: true }; }
  finally { callback.dispose(); for (const arg of args) arg.dispose(); }
  clearGuestTimer(id);
  // An interrupted callback may have left the bot half-updated; any other error was the agent's own.
  if (failure?.fatal) end({ type: 'error', message: failure.message });
  else {
    if (failure) log(`[timer] ${failure.message}`);
    schedulePump();
  }
}

const setTimeoutFunction = vm.newFunction('setTimeout', (callback, delay, ...args) => {
  if (vm.typeof(callback) !== 'function') throw new TypeError('Timer callback must be a function');
  if (timers.size >= 1024) throw new Error('Guest timer limit exceeded');
  const milliseconds = delay ? vm.getNumber(delay) : 0;
  const id = ++nextTimer;
  const timer = { callback: callback.dup(), args: args.map(arg => arg.dup()) };
  timers.set(id, timer);
  armTimer(id, timer, Number.isFinite(milliseconds) && milliseconds >= 1 && milliseconds <= 2147483647 ? Math.trunc(milliseconds) : 1);
  return vm.newNumber(id);
});
vm.setProp(vm.global, 'setTimeout', setTimeoutFunction);
setTimeoutFunction.dispose();
const clearTimeoutFunction = vm.newFunction('clearTimeout', id => { if (id) clearGuestTimer(vm.getNumber(id)); });
vm.setProp(vm.global, 'clearTimeout', clearTimeoutFunction);
clearTimeoutFunction.dispose();

function end(message) {
  if (ended) return;
  ended = true;
  for (const id of timers.keys()) clearGuestTimer(id);
  parentPort.postMessage(message);
  // The parent terminates this worker, including its WASM memory. Dispose the
  // guest handles as well so normal completion checks ownership mistakes.
  for (const deferred of pending.values()) deferred.dispose();
  pending.clear();
  current?.main?.dispose();
  updateHandler?.dispose();
  cadenceHandle?.dispose();
  vm.dispose();
  runtime.dispose();
}

// The script is its own file, run-N.js, whose code starts on this line.
const sourceStart = 3;
let sourceLines = [];

function interrupted(handle) {
  const value = vm.dump(handle);
  return value?.name === 'InternalError' && value.message === 'interrupted';
}

function guestError(handle) {
  const value = vm.dump(handle);
  if (typeof value !== 'object' || value === null) return String(value);
  // QuickJS reports the CPU deadline from the interrupt handler only as "interrupted".
  if (value.name === 'InternalError' && value.message === 'interrupted') {
    // Agent frames on the stack mean the agent's code (or its event listener) was running.
    if (loadingState && !/run-\d+\.js/.test(String(value.stack)))
      return `StateLoadTooSlow: loading the observed world state took over ${stateSliceMs} ms of CPU. Run the script again.`;
    const what = loadingState ? `an event listener ran ${stateSliceMs} ms` : `code ran ${cpuSliceMs} ms`;
    return `CpuLimit: ${what} without awaiting. Do less work between awaits, e.g. a smaller findBlocks maxDistance or await bot.waitForTicks(1) inside long loops${scriptLocation(value.stack)}`;
  }
  // A syntax error past the agent's last line is at the brackets wrapped around its code: its own code ended too soon.
  const at = /run-\d+\.js:(\d+):/.exec(String(value.stack));
  if (value.name === 'SyntaxError' && at && Number(at[1]) - sourceStart >= sourceLines.length) {
    const last = Math.max(sourceLines.findLastIndex(line => line.trim()), 0);
    return `SyntaxError: the script ends before an expression or block in it is complete (at line ${last + 1}: ${sourceLines[last].trim().slice(0, 160)})`;
  }
  return `${value.name ?? 'Error'}: ${value.message ?? 'Script failed'}${scriptLocation(value.stack)}`;
}

// Point at the first frame inside the agent's code, quoting that line.
function scriptLocation(stack) {
  for (const [, line, column] of String(stack ?? '').matchAll(/run-\d+\.js:(\d+):(\d+)/g)) {
    const index = Number(line) - sourceStart;
    if (index < 0 || index >= sourceLines.length) continue;
    return ` (at line ${index + 1}:${column}: ${sourceLines[index].trim().slice(0, 160)})`;
  }
  return '';
}

function log(text) {
  if (look) {
    if (look.logs.length >= 100) throw new Error('Look output limit exceeded');
    look.logs.push(text.slice(0, 2000));
    return;
  }
  // Timers left behind after the script ended have nowhere to log.
  if (!current) return;
  // A script with no deadline logs without a total limit; the runner keeps its latest lines.
  if (current.tailLogs) text = text.slice(0, 2000);
  else {
    current.outputBytes += Buffer.byteLength(text);
    if (current.outputBytes > current.maxOutputBytes) throw new Error('Script output limit exceeded');
  }
  parentPort.postMessage({ type: 'log', text });
}

function pump() {
  if (ended) return;
  scheduled = false;
  startSlice(cpuSliceMs);
  try {
    const jobs = runtime.executePendingJobs(100);
    if (jobs.error) {
      const message = guestError(jobs.error);
      jobs.error.dispose();
      // A look that broke its limits ends alone; the script it ran beside goes on.
      if (look) finishLook({ error: message });
      else end({ type: 'error', message });
      return;
    }
    const looked = look?.main && vm.getPromiseState(look.main);
    if (looked?.type === 'rejected') {
      // A refusal reads the same whether or not it stopped the look's own code.
      const error = look.refused ?? guestError(looked.error);
      looked.error.dispose();
      finishLook({ error });
    } else if (looked?.type === 'fulfilled') {
      const payload = vm.getString(looked.value);
      looked.value.dispose();
      finishLook(look.refused ? { error: look.refused } : Buffer.byteLength(payload) > 64 * 1024 ? { error: 'Look result is over 64 KiB' } : { payload });
    }
    const state = current && vm.getPromiseState(current.main);
    if (state?.type === 'rejected') {
      const message = guestError(state.error);
      state.error.dispose();
      finishRun({ type: 'failed', message });
    } else if (state?.type === 'fulfilled') {
      const payload = vm.getString(state.value);
      state.value.dispose();
      if (Buffer.byteLength(payload) + current.outputBytes > current.maxOutputBytes)
        finishRun({ type: 'failed', message: 'Script output limit exceeded' });
      else finishRun({ type: 'result', payload });
    } else if (runtime.hasPendingJob()) schedulePump();
    else reportCadence();
  } catch (error) { end({ type: 'error', message: String(error.message ?? error) }); }
}

// Once the guest is waiting, say which ticks it needs to see; only changes cross.
function reportCadence() {
  const cadence = vm.getString(vm.unwrapResult(vm.callFunction(cadenceHandle, vm.undefined)));
  if (cadence === reportedCadence) return;
  reportedCadence = cadence;
  parentPort.postMessage({ type: 'cadence', cadence: JSON.parse(cadence) });
}

function finishRun(message) {
  const { id } = current;
  current.main?.dispose();
  current = null;
  // Named, so a script that forgot an await is told which call.
  parentPort.postMessage({ ...message, run: id, pending: [...pending.values()].map(deferred => deferred.operation) });
  schedulePump();
}

function startLook({ id, source }) {
  if (!current?.main || look) {
    parentPort.postMessage({ type: 'looked', id, logs: [], error: look ? 'One look at a time' : 'The script has ended' });
    return;
  }
  // The script first runs to its next wait, so what runs from here is the look alone.
  startSlice(cpuSliceMs);
  for (let round = 0; round < 100 && runtime.hasPendingJob(); round++) {
    const jobs = runtime.executePendingJobs(100);
    if (jobs.error) {
      const message = guestError(jobs.error);
      jobs.error.dispose();
      end({ type: 'error', message });
      return;
    }
  }
  if (vm.getPromiseState(current.main).type !== 'pending') {
    parentPort.postMessage({ type: 'looked', id, logs: [], error: 'The script has ended' });
    schedulePump();
    return;
  }
  look = { id, main: null, floor: nextId, timerFloor: nextTimer, held: [], logs: [] };
  startSlice(cpuSliceMs);
  const result = vm.evalCode(`(async () => {
      const value = await (async () => {
${source}
})();
      return __mcJson.stringify(value) ?? 'null';
    })()`, `look-${id}.js`);
  if (result.error) {
    const error = guestError(result.error);
    result.error.dispose();
    finishLook({ error });
    return;
  }
  look.main = result.value;
  schedulePump();
}

// Ends the look and lets the script go on with what waited. Nothing of the look lives on: its unanswered requests and timers go with it.
function finishLook(outcome) {
  const { id, main, floor, timerFloor, held, logs } = look;
  main?.dispose();
  for (const [request, deferred] of pending) if (request > floor) { deferred.dispose(); pending.delete(request); }
  for (const timer of [...timers.keys()]) if (timer > timerFloor) clearGuestTimer(timer);
  look = null;
  parentPort.postMessage({ type: 'looked', id, logs, ...outcome });
  for (const message of held) receive(message);
  for (const [timer, state] of [...timers]) if (state.late) { state.late = false; fireTimer(timer); }
  schedulePump();
}

function schedulePump() {
  if (scheduled || ended) return;
  scheduled = true;
  setImmediate(pump);
}

function run({ id, source, modules: imports, dir, args, maxOutputBytes, tailLogs }) {
  if (current) throw new Error('A script is already running in this context');
  modules = imports ?? {};
  scriptDir = dir ?? '.';
  sourceLines = source.split('\n');
  loadingState = false;
  startSlice(cpuSliceMs);
  const argsHandle = vm.newString(args);
  vm.setProp(vm.global, '__mcArgs', argsHandle);
  argsHandle.dispose();
  // Set before the script starts, so what it logs before its first await is kept.
  current = { id, main: null, outputBytes: 0, maxOutputBytes, tailLogs };
  // __mcJson, __mcStart and __mcFinish are constants, so the script cannot replace them.
  // The script starts once the blocks around the body have all arrived, so its first blockAt and findBlocks see them.
  // The returned promise contains a JSON string, never a host object or handle.
  const result = vm.evalCode(`((args) => (async () => {
      await __mcStart(); const value = await (async () => {
${source}
})();
      await __mcFinish();
      return __mcJson.stringify(value) ?? 'null';
    })())(__mcJson.parse(__mcArgs))`, `run-${id}.js`);
  if (result.error) {
    let message = guestError(result.error);
    result.error.dispose();
    if (message.includes('SyntaxError') && /^\s*import\s*[\w{*'"]/m.test(source))
      message += `. A script is the body of an async function, so it can't have import declarations: load your own file with const { name } = await import('./file.js')`;
    finishRun({ type: 'failed', message });
    return;
  }
  current.main = result.value;
  schedulePump();
}

const request = vm.newFunction('__mcRequest', (operationHandle, payloadHandle) => {
  if (vm.typeof(operationHandle) !== 'string' || vm.typeof(payloadHandle) !== 'string')
    throw new Error('Minecraft requests require string operation and JSON payload');
  const operation = vm.getString(operationHandle);
  const payload = vm.getString(payloadHandle);
  if (operation.length > 128 || Buffer.byteLength(payload) > 8 * 1024 * 1024 || pending.size >= 32)
    throw new Error('Invalid or excessive script request');
  if (look && !LOOK_READS.has(operation)) {
    const refusal = 'A look only reads. Your script has control: to act, write a file or change a setting, replace it or wait for it';
    look.refused ??= refusal;
    throw new Error(refusal);
  }
  const deferred = vm.newPromise();
  const id = ++nextId;
  deferred.operation = operation;
  pending.set(id, deferred);
  parentPort.postMessage({ type: 'request', id, operation, payload });
  return deferred.handle;
});
vm.setProp(vm.global, '__mcRequest', request);
request.dispose();
// The library refuses, as it is asked, what a look can't do. A refusal fails the look even when the look didn't wait for it.
const looking = vm.newFunction('__mcLooking', refusal => {
  if (look && refusal && vm.typeof(refusal) === 'string') look.refused ??= vm.getString(refusal);
  return look ? vm.true : vm.false;
});
vm.setProp(vm.global, '__mcLooking', looking);
looking.dispose();
const logFunction = vm.newFunction('__mcLog', textHandle => {
  if (vm.typeof(textHandle) !== 'string') throw new Error('Invalid script log');
  log(vm.getString(textHandle));
});
vm.setProp(vm.global, '__mcLog', logFunction);
logFunction.dispose();
// A listener's own error is logged and the listener stays; the bot's state is intact.
const fault = vm.newFunction('__mcFault', (eventHandle, errorHandle) => {
  // Past the output limit the fault is dropped, never thrown back into the frame being applied.
  try { log(`[${vm.getString(eventHandle)} listener] ${guestError(errorHandle)}`); } catch {}
});
vm.setProp(vm.global, '__mcFault', fault);
fault.dispose();

parentPort.on('message', receive);

function receive(message) {
  if (ended) return;
  if (message.type === 'look') {
    try { startLook(message); }
    catch (error) { end({ type: 'error', message: String(error.message ?? error) }); }
    return;
  }
  // Out of time: the look is dropped where it waits.
  if (message.type === 'lookEnd') {
    if (look?.id === message.id) finishLook({ error: message.error });
    return;
  }
  // What is the script's waits until the look is over.
  if (look && (message.type === 'update' || message.type === 'response' && message.id <= look.floor)) { look.held.push(message); return; }
  if (message.type === 'init') {
    try { init(message); }
    catch (error) { end({ type: 'error', message: String(error.message ?? error) }); }
    return;
  }
  if (message.type === 'pause') {
    if (message.paused === paused) return;
    paused = message.paused;
    const now = performance.now();
    for (const [id, timer] of timers) {
      if (paused) { clearTimeout(timer.host); timer.remaining = Math.max(0, timer.due - now); }
      else armTimer(id, timer, timer.remaining);
    }
    return;
  }
  if (message.type === 'run') {
    try { run(message); }
    catch (error) { end({ type: 'error', message: String(error.message ?? error) }); }
    return;
  }
  if (message.type === 'update') {
    loadingState = true;
    startSlice(stateSliceMs);
    try {
      if (!updateHandler || message.id !== nextUpdate || typeof message.payload !== 'string' ||
          Buffer.byteLength(message.payload) > 8 * 1024 * 1024)
        throw new Error('Invalid script update');
      const payload = vm.newString(message.payload);
      const result = vm.callFunction(updateHandler, vm.undefined, payload);
      payload.dispose();
      if (result.error) {
        const error = guestError(result.error);
        result.error.dispose();
        throw new Error(error);
      }
      result.value.dispose();
      parentPort.postMessage({ type: 'updated', id: nextUpdate++ });
      loadingState = false;
      // Resume awaits resolved by this frame before receiving another frame.
      pump();
    } catch (error) { end({ type: 'error', message: String(error.message ?? error) }); }
    return;
  }
  if (message.type !== 'response') return;
  const deferred = pending.get(message.id);
  if (!deferred) return;
  startSlice(cpuSliceMs);
  const value = message.error === undefined ? vm.newString(message.payload) : vm.newError(message.error);
  try {
    if (message.error !== undefined && typeof message.code === 'string') {
      const code = vm.newString(message.code);
      vm.setProp(value, 'code', code);
      code.dispose();
    }
    if (message.error === undefined) deferred.resolve(value);
    else deferred.reject(value);
  } finally {
    value.dispose();
    deferred.dispose();
    pending.delete(message.id);
  }
  schedulePump();
}

// Loading the library, registry/class initialization and the first chunks are trusted
// setup, not agent execution. Give each its own bounded slice before applying the
// agent's CPU limit; keep both under the same memory and wall-time limits.
function evalSetup(source, file) {
  loadingState = true;
  startSlice(stateSliceMs);
  const setup = vm.evalCode(source, file);
  if (setup.error) {
    const message = guestError(setup.error);
    setup.error.dispose();
    throw new Error(message);
  }
  setup.value.dispose();
  loadingState = false;
}

// Sets this context up for its script: its initial state, then the bootstrap that builds the bot from it.
function init({ bootstrap, cpuSliceMs: slice, initial }) {
  if (initialized) throw new Error('Script worker set up twice');
  initialized = true;
  cpuSliceMs = slice;
  const handle = vm.newString(initial);
  vm.setProp(vm.global, '__mcInitial', handle);
  handle.dispose();
  evalSetup(bootstrap, 'minecraft-bootstrap.js');
  for (const [name, assign] of [['__mcUpdate', h => { updateHandler = h; }], ['__mcCadence', h => { cadenceHandle = h; }]]) {
    const handle = vm.getProp(vm.global, name);
    if (vm.typeof(handle) !== 'function') throw new Error(`Script bootstrap has no ${name}`);
    assign(handle);
  }
  parentPort.postMessage({ type: 'ready' });
}

try {
  const tables = vm.newString(data);
  vm.setProp(vm.global, '__mcGameDataJson', tables);
  tables.dispose();
  evalSetup(`
    // Captured before agent code can replace the globals. BigInts, such as
    // bot.time.bigTime, become numbers, or strings when too large.
    const __mcJson = (({ parse, stringify }) => Object.freeze({ parse, stringify: value => stringify(value,
      (key, v) => typeof v !== 'bigint' ? v : Number.isSafeInteger(Number(v)) ? Number(v) : String(v)) }))(JSON);
    const console = Object.freeze({
      log: (...values) => __mcLog(values.map(v => typeof v === 'string' ? v : __mcJson.stringify(v)).join(' ')),
    });
    const __mcGameData = __mcJson.parse(__mcGameDataJson);
    delete globalThis.__mcGameDataJson;
    ${library}
  `, 'minecraft-library.js');
  parentPort.postMessage({ type: 'loaded' });
} catch (error) { end({ type: 'error', message: String(error.message ?? error) }); }
