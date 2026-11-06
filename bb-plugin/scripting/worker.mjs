import { parentPort, workerData } from 'node:worker_threads';
import { getQuickJS } from 'quickjs-emscripten';

// One body's script context. It runs each script the host sends in the same
// global scope, so listeners a script leaves on bot outlive it.
const { bootstrap, cpuSliceMs } = workerData;
const quickjs = await getQuickJS();
const runtime = quickjs.newRuntime();
runtime.setMemoryLimit(64 * 1024 * 1024);
runtime.setMaxStackSize(512 * 1024);
const vm = runtime.newContext();
const initial = vm.newString(workerData.initial);
vm.setProp(vm.global, '__mcInitial', initial);
initial.dispose();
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
const pending = new Map();
let nextId = 0;
let updateHandler, listenersHandle;
let nextUpdate = 1;
let ended = false;
let scheduled = false;
// The script now running, if any. Between scripts only listeners and timers run.
let current = null;
// Until the first script runs, an empty context is not yet finished.
let started = false, quiet = false;
// Logs between scripts are capped too, so a chatty listener cannot flood the host.
let idleOutputBytes = 0, idleOutputDropped = false;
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
  if (!timer.repeat || failure) clearGuestTimer(id);
  else if (timers.has(id)) armTimer(id, timer, timer.delay);
  // An interrupted callback may have left the bot half-updated; any other error was the agent's own.
  if (failure?.fatal) end({ type: 'error', message: failure.message });
  else {
    if (failure) log(`[timer] ${failure.message}`);
    schedulePump();
  }
}

for (const [name, repeat] of [['setTimeout', false]]) {
  const fn = vm.newFunction(name, (callback, delay, ...args) => {
    if (vm.typeof(callback) !== 'function') throw new TypeError('Timer callback must be a function');
    if (timers.size >= 1024) throw new Error('Guest timer limit exceeded');
    const milliseconds = delay ? vm.getNumber(delay) : 0;
    const id = ++nextTimer;
    const timer = { callback: callback.dup(), args: args.map(arg => arg.dup()), repeat,
      delay: Number.isFinite(milliseconds) && milliseconds >= 1 && milliseconds <= 2147483647 ? Math.trunc(milliseconds) : 1 };
    timers.set(id, timer);
    armTimer(id, timer, timer.delay);
    return vm.newNumber(id);
  });
  vm.setProp(vm.global, name, fn);
  fn.dispose();
}
for (const name of ['clearTimeout']) {
  const fn = vm.newFunction(name, id => { if (id) clearGuestTimer(vm.getNumber(id)); });
  vm.setProp(vm.global, name, fn);
  fn.dispose();
}

function end(message) {
  if (ended) return;
  ended = true;
  for (const id of timers.keys()) clearGuestTimer(id);
  parentPort.postMessage(message);
  // The parent terminates this worker, including its WASM memory. Dispose the
  // guest handles as well so normal completion checks ownership mistakes.
  for (const deferred of pending.values()) deferred.dispose();
  pending.clear();
  current?.main.dispose();
  updateHandler?.dispose();
  listenersHandle?.dispose();
  vm.dispose();
  runtime.dispose();
}

// Each script is its own file, run-N.js, whose code starts on this line.
const sourceStart = 3;
// Listeners can fail long after their script ended, so recent scripts stay quotable.
const sources = new Map();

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
      return `StateLoadTooSlow: loading the observed world state took over ${stateSliceMs} ms of CPU. Run the script again; if it keeps happening, report it with bot.reportBug`;
    const what = loadingState ? `an event listener ran ${stateSliceMs} ms` : `code ran ${cpuSliceMs} ms`;
    return `CpuLimit: ${what} without awaiting. Do less work between awaits, e.g. a smaller findBlocks maxDistance or await bot.waitForTicks(1) inside long loops${scriptLocation(value.stack)}`;
  }
  return `${value.name ?? 'Error'}: ${value.message ?? 'Script failed'}${scriptLocation(value.stack)}`;
}

// Point at the first frame inside the agent's code, quoting that line.
function scriptLocation(stack) {
  for (const [, run, line, column] of String(stack ?? '').matchAll(/run-(\d+)\.js:(\d+):(\d+)/g)) {
    const lines = sources.get(Number(run));
    const index = Number(line) - sourceStart;
    if (!lines || index < 0 || index >= lines.length) continue;
    const script = current && current.id === Number(run) ? '' : 'an earlier script, ';
    return ` (at ${script}line ${index + 1}:${column}: ${lines[index].trim().slice(0, 160)})`;
  }
  return '';
}

function log(text) {
  if (current) {
    current.outputBytes += Buffer.byteLength(text);
    if (current.outputBytes > current.maxOutputBytes) throw new Error('Script output limit exceeded');
  } else {
    idleOutputBytes += Buffer.byteLength(text);
    if (idleOutputBytes > 64 * 1024) {
      if (!idleOutputDropped) parentPort.postMessage({ type: 'log', text: '[later logs dropped: over 64 KB since your last script]' });
      idleOutputDropped = true;
      return;
    }
  }
  parentPort.postMessage({ type: 'log', text });
}

function listeners() {
  return JSON.parse(vm.getString(vm.unwrapResult(vm.callFunction(listenersHandle, vm.undefined))));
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
      end({ type: 'error', message });
      return;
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
    else if (started && !current && !quiet && !pending.size && !Object.keys(listeners()).length) {
      // Nothing left that the agent asked to keep running.
      quiet = true;
      parentPort.postMessage({ type: 'quiet' });
    }
  } catch (error) { end({ type: 'error', message: String(error.message ?? error) }); }
}

function finishRun(message) {
  const { id } = current;
  current.main?.dispose();
  current = null;
  idleOutputBytes = 0;
  idleOutputDropped = false;
  parentPort.postMessage({ ...message, run: id, listeners: listeners(), pending: pending.size });
  schedulePump();
}

function schedulePump() {
  if (scheduled || ended) return;
  scheduled = true;
  setImmediate(pump);
}

function run({ id, source, args, maxOutputBytes }) {
  if (current) throw new Error('A script is already running in this context');
  sources.set(id, source.split('\n'));
  for (const old of sources.keys()) if (sources.size > 32 && old !== id) sources.delete(old);
  started = true;
  quiet = false;
  loadingState = false;
  startSlice(cpuSliceMs);
  const argsHandle = vm.newString(args);
  vm.setProp(vm.global, '__mcArgs', argsHandle);
  argsHandle.dispose();
  // __mcJson and __mcFinish are constants, so earlier scripts cannot replace them.
  // The returned promise contains a JSON string, never a host object or handle.
  const result = vm.evalCode(`((args) => (async () => {
      const value = await (async () => {
${source}
})();
      await __mcFinish();
      return __mcJson.stringify(value) ?? 'null';
    })())(__mcJson.parse(__mcArgs))`, `run-${id}.js`);
  if (result.error) {
    const message = guestError(result.error);
    result.error.dispose();
    current = { id, main: null, outputBytes: 0, maxOutputBytes };
    finishRun({ type: 'failed', message });
    return;
  }
  current = { id, main: result.value, outputBytes: 0, maxOutputBytes };
  schedulePump();
}

const request = vm.newFunction('__mcRequest', (operationHandle, payloadHandle) => {
  if (vm.typeof(operationHandle) !== 'string' || vm.typeof(payloadHandle) !== 'string')
    throw new Error('Minecraft requests require string operation and JSON payload');
  const operation = vm.getString(operationHandle);
  const payload = vm.getString(payloadHandle);
  if (operation.length > 128 || Buffer.byteLength(payload) > 8 * 1024 * 1024 || pending.size >= 32)
    throw new Error('Invalid or excessive script request');
  const deferred = vm.newPromise();
  const id = ++nextId;
  pending.set(id, deferred);
  parentPort.postMessage({ type: 'request', id, operation, payload });
  return deferred.handle;
});
vm.setProp(vm.global, '__mcRequest', request);
request.dispose();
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

parentPort.on('message', message => {
  if (ended) return;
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
});

// Registry/class initialization and the first chunks are trusted setup, not agent
// execution. Give them their own bounded slice before applying the agent's CPU
// limit; keep both under the same memory and wall-time limits.
loadingState = true;
startSlice(stateSliceMs);
try {
  const setup = vm.evalCode(`
    // Captured before agent code can replace the globals. BigInts, such as
    // bot.time.bigTime, become numbers, or strings when too large.
    const __mcJson = (({ parse, stringify }) => Object.freeze({ parse, stringify: value => stringify(value,
      (key, v) => typeof v !== 'bigint' ? v : Number.isSafeInteger(Number(v)) ? Number(v) : String(v)) }))(JSON);
    const console = Object.freeze({
      log: (...values) => __mcLog(values.map(v => typeof v === 'string' ? v : __mcJson.stringify(v)).join(' ')),
    });
    ${bootstrap}
  `, 'minecraft-bootstrap.js');
  if (setup.error) {
    const message = guestError(setup.error);
    setup.error.dispose();
    throw new Error(message);
  }
  setup.value.dispose();
  for (const [name, assign] of [['__mcUpdate', h => { updateHandler = h; }], ['__mcListeners', h => { listenersHandle = h; }]]) {
    const handle = vm.getProp(vm.global, name);
    if (vm.typeof(handle) !== 'function') throw new Error(`Script bootstrap has no ${name}`);
    assign(handle);
  }
  loadingState = false;
  parentPort.postMessage({ type: 'ready' });
} catch (error) { end({ type: 'error', message: String(error.message ?? error) }); }
