import { Worker } from 'node:worker_threads';

const clock = ms => `${Math.floor(ms / 3_600_000)}:${String(Math.floor(ms / 60_000) % 60).padStart(2, '0')}:${String(Math.floor(ms / 1000) % 60).padStart(2, '0')}`;

// The script's own doing (its CPU or memory limit, a broken sandbox), as opposed to something outside ending it.
const sandboxed = error => Object.assign(error instanceof Error ? error : new Error(String(error)), { sandbox: true });

// For each game's tables, a worker with the library and those tables already loaded, waiting for the next context.
// Each context still takes a worker of its own that nothing ran in before; a spare only moves loading ahead of the
// script that needs it. One per connected game, the last four.
const spares = new Map();

function startWorker(library, data, workerUrl) {
  const worker = new Worker(workerUrl, {
    workerData: { library, data },
    resourceLimits: { maxOldGenerationSizeMb: 128, stackSizeMb: 4 },
  });
  const started = { worker, library, workerUrl: String(workerUrl), exited: false };
  started.loaded = new Promise((resolve, reject) => {
    const loading = message => {
      worker.off('message', loading);
      if (message.type === 'loaded') resolve();
      else reject(sandboxed(new Error(String(message.message ?? 'Invalid script worker message').slice(0, 4096))));
    };
    worker.on('message', loading);
    worker.on('error', error => reject(sandboxed(error)));
    worker.on('exit', code => { started.exited = true; reject(sandboxed(new Error(`Script worker exited (${code})`))); });
  });
  // A worker that couldn't load the library is no use to the next script either.
  started.loaded.catch(() => { started.exited = true; });
  return started;
}

function takeWorker(library, data, workerUrl) {
  let taken = spares.get(data);
  spares.delete(data);
  if (!taken || taken.exited || taken.library !== library || taken.workerUrl !== String(workerUrl)) {
    if (taken) void taken.worker.terminate();
    taken = startWorker(library, data, workerUrl);
  }
  taken.worker.ref();
  // An idle spare doesn't keep the process alive.
  const spare = startWorker(library, data, workerUrl);
  spare.worker.unref();
  spares.set(data, spare);
  if (spares.size > 4) {
    const [oldest, worker] = spares.entries().next().value;
    void worker.worker.terminate();
    spares.delete(oldest);
  }
  return taken;
}

/** Ends the spare workers, when the plugin stops. */
export function closeSpare() {
  for (const spare of spares.values()) void spare.worker.terminate();
  spares.clear();
}

// This boundary accepts only JSON. The worker has no bridge credentials, and
// the caller must validate every operation against the current body/session.
// A context runs one script. library is trusted code every context loads first; bootstrap then sets this one up from initial.
export async function openContext({
  library = '', data = '{}', bootstrap = '', onRequest, onUpdates, onCadence, pause, cpuSliceMs = 1000, initial = null,
  workerUrl = new URL('./worker.mjs', import.meta.url),
}) {
  if (typeof library !== 'string' || typeof data !== 'string' || typeof bootstrap !== 'string' || typeof onRequest !== 'function' ||
      (onUpdates !== undefined && typeof onUpdates !== 'function'))
    throw new Error('Invalid script runner configuration');
  if (!Number.isSafeInteger(cpuSliceMs) || cpuSliceMs < 1 || cpuSliceMs > 1000) throw new Error('Invalid cpuSliceMs');
  const controller = new AbortController();
  const pending = new Set();
  let runs = 0;
  let current;
  // Looks waiting for their result, by id.
  let looks = 0;
  const looking = new Map();
  let updates = 0;
  let updatePending;
  let ready = false;
  let closed;
  let settleReady;
  const opened = new Promise((resolve, reject) => { settleReady = error => error ? reject(error) : resolve(); });
  let settleClosed;
  const ended = new Promise(resolve => { settleClosed = resolve; });
  const { worker, loaded } = takeWorker(library, data, workerUrl);
  try { await loaded; }
  catch (error) { void worker.terminate(); throw error; }

  function close(error) {
    if (closed) return;
    closed = error ?? new Error('Script context ended');
    // Stopping local execution is not evidence that a world mutation was undone.
    controller.abort(closed);
    updatePending?.reject(closed);
    updatePending = undefined;
    if (current) {
      const run = current;
      current = undefined;
      run.reject(Object.assign(closed, stats(run), { outstandingRequests: pending.size }));
    }
    for (const waiting of looking.values()) { clearTimeout(waiting.timer); waiting.reject(closed); }
    looking.clear();
    settleReady(closed);
    if (pause) pause.set = undefined;
    void worker.terminate().then(() => settleClosed(closed));
  }

  function stats(run) {
    return { requests: run.requests, completedRequests: run.completedRequests,
      elapsedMs: Math.round(performance.now() - run.started), logs: run.logs };
  }

  const broke = error => close(sandboxed(error));

  // The caller says when the game pauses, to freeze or restart guest timers.
  if (pause) pause.set = paused => { if (!closed) worker.postMessage({ type: 'pause', paused }); };
  worker.on('error', broke);
  worker.on('exit', code => broke(new Error(`Script worker exited (${code})`)));
  worker.on('message', message => {
    if (closed) return;
    try {
      if (message.type === 'ready') {
        if (ready) throw new Error('Script worker announced ready twice');
        ready = true;
        settleReady();
        if (onUpdates) {
          const send = async value => {
            controller.signal.throwIfAborted();
            if (updatePending) throw new Error('Await each script update before sending the next');
            const payload = JSON.stringify(value);
            if (typeof payload !== 'string' || Buffer.byteLength(payload) > 8 * 1024 * 1024)
              throw new Error('Invalid or excessive script update');
            await new Promise((resolve, reject) => {
              updatePending = { resolve, reject };
              worker.postMessage({ type: 'update', id: updates + 1, payload });
            });
          };
          Promise.resolve().then(() => onUpdates(send, controller.signal)).catch(error => {
            close(error instanceof Error ? error : new Error(String(error)));
          });
        }
      } else if (message.type === 'updated') {
        if (!updatePending || message.id !== updates + 1) throw new Error('Unexpected script update acknowledgement');
        updates++;
        updatePending.resolve();
        updatePending = undefined;
      } else if (message.type === 'request') {
        const { id, operation, payload } = message;
        if (pending.size >= 32 || typeof operation !== 'string' || operation.length > 128 ||
            typeof payload !== 'string' || Buffer.byteLength(payload) > 8 * 1024 * 1024)
          throw new Error('Invalid or excessive script request');
        const arguments_ = JSON.parse(payload);
        const run = current;
        if (run) run.requests++;
        pending.add(id);
        Promise.resolve().then(() => {
          controller.signal.throwIfAborted();
          return onRequest(operation, arguments_, controller.signal);
        }).then(value => {
          if (closed) return;
          const payload = JSON.stringify(value ?? null);
          if (Buffer.byteLength(payload) > 8 * 1024 * 1024)
            throw new Error('Script response exceeds 8 MiB');
          if (run) run.completedRequests++;
          pending.delete(id);
          worker.postMessage({ type: 'response', id, payload });
        }).catch(error => {
          if (closed) return;
          pending.delete(id);
          worker.postMessage({ type: 'response', id, error: String(error?.message ?? error).slice(0, 4096),
            code: typeof error?.code === 'string' ? error.code.slice(0, 80) : undefined });
        });
      } else if (message.type === 'log') {
        if (typeof message.text !== 'string') throw new Error('Invalid script log');
        if (!current) throw new Error('Script log with no script running');
        if (current.logs.length >= 1000) {
          if (!current.tailLogs) throw new Error('Script output limit exceeded');
          current.logs.shift();
        }
        // A long run's lines say when they were logged, as h:mm:ss since it started.
        current.logs.push(current.tailLogs ? `${clock(performance.now() - current.started)} ${message.text}` : message.text);
      } else if (message.type === 'result' || message.type === 'failed') {
        if (!current || message.run !== current.id) throw new Error('Unexpected script result');
        const run = current;
        current = undefined;
        const outcome = { ...stats(run), pending: message.pending };
        if (message.type === 'failed') run.reject(Object.assign(new Error(String(message.message).slice(0, 4096)), outcome));
        else run.resolve({ value: JSON.parse(message.payload), ...outcome });
      } else if (message.type === 'looked') {
        const waiting = looking.get(message.id);
        if (!waiting) throw new Error('Unexpected look result');
        looking.delete(message.id);
        clearTimeout(waiting.timer);
        if (message.error !== undefined) waiting.reject(Object.assign(new Error(String(message.error).slice(0, 4096)), { logs: message.logs }));
        else waiting.resolve({ value: JSON.parse(message.payload), logs: message.logs });
      } else if (message.type === 'cadence') {
        onCadence?.(message.cadence);
      } else if (message.type === 'error') {
        broke(new Error(String(message.message).slice(0, 4096)));
      } else throw new Error('Invalid script worker message');
    } catch (error) { broke(error); }
  });
  worker.postMessage({ type: 'init', bootstrap, cpuSliceMs, initial: JSON.stringify(initial) });
  await opened;

  return {
    signal: controller.signal,
    /** Resolves with the error that ended the context once its worker is gone. */
    ended,
    get running() { return !!current; },
    get closed() { return closed; },
    close,
    /** What the running script has logged so far. */
    get logs() { return current?.logs ?? []; },
    /** Runs a short read-only snippet beside the running script, which stands still meanwhile, and resolves with its value and logs. */
    look({ source, timeoutMs = 5000 }) {
      if (closed) return Promise.reject(closed);
      if (!current) return Promise.reject(new Error('The script has ended'));
      if (typeof source !== 'string' || Buffer.byteLength(source) > 64 * 1024)
        return Promise.reject(new Error('Look source must be a string of at most 64 KiB'));
      return new Promise((resolve, reject) => {
        const id = ++looks;
        const error = `A look has ${timeoutMs / 1000} s and sees one moment: it can't wait for ticks or events`;
        const timer = setTimeout(() => { if (!closed) worker.postMessage({ type: 'lookEnd', id, error }); }, timeoutMs);
        looking.set(id, { resolve, reject, timer });
        worker.postMessage({ type: 'look', id, source });
      });
    },
    // tailLogs: a script with no deadline keeps its latest 1000 lines instead of failing at the output limit.
    // modules: the agent's own files the script may import, by their path in its working folder; dir: where the script is.
    run({ source, modules = {}, dir = '.', args = null, maxOutputBytes = 64 * 1024, tailLogs = false }) {
      if (closed) return Promise.reject(closed);
      if (current) return Promise.reject(new Error('A script is already running in this context'));
      if (typeof source !== 'string' || Buffer.byteLength(source) > 256 * 1024)
        return Promise.reject(new Error('Script source must be a string of at most 256 KiB'));
      if (typeof dir !== 'string' || typeof modules !== 'object' || !modules || Object.values(modules).some(text => typeof text !== 'string'))
        return Promise.reject(new Error('Invalid script modules'));
      if (!Number.isSafeInteger(maxOutputBytes) || maxOutputBytes < 1 || maxOutputBytes > 1024 * 1024)
        return Promise.reject(new Error('Invalid maxOutputBytes'));
      return new Promise((resolve, reject) => {
        current = { id: ++runs, resolve, reject, logs: [], tailLogs, requests: 0, completedRequests: 0, started: performance.now() };
        worker.postMessage({ type: 'run', id: current.id, source, modules, dir, args: JSON.stringify(args), maxOutputBytes, tailLogs });
      });
    },
  };
}
