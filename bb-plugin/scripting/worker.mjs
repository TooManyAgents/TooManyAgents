import { parentPort, workerData } from 'node:worker_threads';
import { getQuickJS } from 'quickjs-emscripten';

const { source, bootstrap, cpuSliceMs, maxOutputBytes } = workerData;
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
let main;
let updateHandler;
let nextUpdate = 1;
let ended = false;
let scheduled = false;
let outputBytes = 0;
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
      failure = guestError(result.error);
      result.error.dispose();
    } else result.value.dispose();
  } catch (error) { failure = String(error.message ?? error); }
  finally { callback.dispose(); for (const arg of args) arg.dispose(); }
  if (!timer.repeat || failure) clearGuestTimer(id);
  else if (timers.has(id)) armTimer(id, timer, timer.delay);
  if (failure) end({ type: 'error', message: failure });
  else schedulePump();
}

for (const [name, repeat] of [['setTimeout', false]]) {
  const fn = vm.newFunction(name, (callback, delay, ...args) => {
    if (vm.typeof(callback) !== 'function') throw new TypeError('Timer callback must be a function');
    if (timers.size >= 1024 || nextTimer >= 10_000) throw new Error('Guest timer limit exceeded');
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
  main?.dispose();
  updateHandler?.dispose();
  vm.dispose();
  runtime.dispose();
}

// The agent's code starts on this line of minecraft-script.js (see evalCode below).
const sourceStart = 4;
const sourceLines = source.split('\n');

function guestError(handle) {
  const value = vm.dump(handle);
  if (typeof value !== 'object' || value === null) return String(value);
  // QuickJS reports the CPU deadline from the interrupt handler only as "interrupted".
  if (value.name === 'InternalError' && value.message === 'interrupted') {
    // Agent frames on the stack mean the agent's code (or its event listener) was running.
    if (loadingState && !String(value.stack).includes('minecraft-script.js'))
      return `StateLoadTooSlow: loading the observed world state took over ${stateSliceMs} ms of CPU. Run the script again; if it keeps happening, report it with bot.reportBug`;
    const what = loadingState ? `an event listener ran ${stateSliceMs} ms` : `code ran ${cpuSliceMs} ms`;
    return `CpuLimit: ${what} without awaiting. Do less work between awaits, e.g. a smaller findBlocks maxDistance or await bot.waitForTicks(1) inside long loops${scriptLocation(value.stack)}`;
  }
  return `${value.name ?? 'Error'}: ${value.message ?? 'Script failed'}${scriptLocation(value.stack)}`;
}

// Point at the first frame inside the agent's code, quoting that line.
function scriptLocation(stack) {
  for (const [, line, column] of String(stack ?? '').matchAll(/minecraft-script\.js:(\d+):(\d+)/g)) {
    const index = Number(line) - sourceStart;
    if (index < 0 || index >= sourceLines.length) continue;
    return ` (at line ${index + 1}:${column}: ${sourceLines[index].trim().slice(0, 160)})`;
  }
  return '';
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
    const state = vm.getPromiseState(main);
    if (state.type === 'rejected') {
      const message = guestError(state.error);
      state.error.dispose();
      end({ type: 'error', message });
    } else if (state.type === 'fulfilled') {
      const payload = vm.getString(state.value);
      state.value.dispose();
      if (pending.size) throw new Error('Script ended with unawaited host operations');
      if (Buffer.byteLength(payload) + outputBytes > maxOutputBytes) throw new Error('Script output limit exceeded');
      end({ type: 'result', payload });
    } else if (runtime.hasPendingJob()) schedulePump();
  } catch (error) { end({ type: 'error', message: String(error.message ?? error) }); }
}

function schedulePump() {
  if (scheduled || ended) return;
  scheduled = true;
  setImmediate(pump);
}

const request = vm.newFunction('__mcRequest', (operationHandle, payloadHandle) => {
  if (vm.typeof(operationHandle) !== 'string' || vm.typeof(payloadHandle) !== 'string')
    throw new Error('Minecraft requests require string operation and JSON payload');
  const operation = vm.getString(operationHandle);
  const payload = vm.getString(payloadHandle);
  if (operation.length > 128 || Buffer.byteLength(payload) > 8 * 1024 * 1024 || pending.size >= 32 || nextId >= 10_000)
    throw new Error('Invalid or excessive script request');
  const deferred = vm.newPromise();
  const id = ++nextId;
  pending.set(id, deferred);
  parentPort.postMessage({ type: 'request', id, operation, payload });
  return deferred.handle;
});
vm.setProp(vm.global, '__mcRequest', request);
request.dispose();
const log = vm.newFunction('__mcLog', textHandle => {
  if (vm.typeof(textHandle) !== 'string') throw new Error('Invalid script log');
  const text = vm.getString(textHandle);
  outputBytes += Buffer.byteLength(text);
  if (outputBytes > maxOutputBytes) throw new Error('Script output limit exceeded');
  parentPort.postMessage({ type: 'log', text });
});
vm.setProp(vm.global, '__mcLog', log);
log.dispose();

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
  if (message.type === 'update') {
    loadingState = true;
    startSlice(stateSliceMs);
    try {
      if (!updateHandler || message.id !== nextUpdate || typeof message.payload !== 'string' ||
          Buffer.byteLength(message.payload) > 8 * 1024 * 1024 || nextUpdate > 10_000)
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
    const console = Object.freeze({
      log: (...values) => __mcLog(values.map(v => typeof v === 'string' ? v : JSON.stringify(v)).join(' ')),
    });
    ${bootstrap}
  `, 'minecraft-bootstrap.js');
  if (setup.error) {
    const message = guestError(setup.error);
    setup.error.dispose();
    throw new Error(message);
  }
  setup.value.dispose();
  if (workerData.updates) {
    updateHandler = vm.getProp(vm.global, '__mcUpdate');
    if (vm.typeof(updateHandler) !== 'function') throw new Error('Script bootstrap has no update handler');
  }
  // Capture serialization before guest code can replace the global function.
  // The returned promise contains a JSON string, never a host object or handle.
  loadingState = false;
  startSlice(cpuSliceMs);
  const result = vm.evalCode(`
    ((serialize, finish) => (async () => {
      const value = await (async () => {
${source}
})();
      if (finish) await finish();
      return serialize(value) ?? 'null';
    })())(JSON.stringify, typeof __mcFinish === 'function' ? __mcFinish : null)
  `, 'minecraft-script.js');
  if (result.error) {
    const message = guestError(result.error);
    result.error.dispose();
    end({ type: 'error', message });
  } else {
    main = result.value;
    parentPort.postMessage({ type: 'ready' });
    schedulePump();
  }
} catch (error) { end({ type: 'error', message: String(error.message ?? error) }); }
