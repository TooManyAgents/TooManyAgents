import { Worker } from 'node:worker_threads';

// This boundary accepts only JSON. The worker has no bridge credentials, and
// the caller must validate every operation against the current body/session.
// A context runs one script at a time; the listeners a script leaves keep it open.
export async function openContext({
  bootstrap = '', onRequest, onUpdates, pause, cpuSliceMs = 1000, initial = null,
  workerUrl = new URL('./worker.mjs', import.meta.url),
}) {
  if (typeof bootstrap !== 'string' || typeof onRequest !== 'function' ||
      (onUpdates !== undefined && typeof onUpdates !== 'function'))
    throw new Error('Invalid script runner configuration');
  if (!Number.isSafeInteger(cpuSliceMs) || cpuSliceMs < 1 || cpuSliceMs > 1000) throw new Error('Invalid cpuSliceMs');
  const controller = new AbortController();
  const pending = new Set();
  // Logs from listeners and timers while no script runs, for the next script's result.
  let idleLogs = [];
  let listeners = {};
  let runs = 0;
  let current;
  let updates = 0;
  let updatePending;
  let ready = false;
  let closed;
  let settleReady;
  const opened = new Promise((resolve, reject) => { settleReady = error => error ? reject(error) : resolve(); });
  let settleClosed;
  const ended = new Promise(resolve => { settleClosed = resolve; });
  const worker = new Worker(workerUrl, {
    workerData: { bootstrap, cpuSliceMs, initial: JSON.stringify(initial) },
    resourceLimits: { maxOldGenerationSizeMb: 128, stackSizeMb: 4 },
  });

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
    settleReady(closed);
    if (pause) pause.set = undefined;
    void worker.terminate().then(() => settleClosed(closed));
  }

  function stats(run) {
    return { requests: run.requests, completedRequests: run.completedRequests,
      elapsedMs: Math.round(performance.now() - run.started), logs: run.logs };
  }

  // The caller says when the game pauses, to freeze or restart guest timers.
  if (pause) pause.set = paused => { if (!closed) worker.postMessage({ type: 'pause', paused }); };
  worker.on('error', error => close(error));
  worker.on('exit', code => close(new Error(`Script worker exited (${code})`)));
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
        if (current) {
          if (current.logs.length >= 1000) throw new Error('Script output limit exceeded');
          current.logs.push(message.text);
        } else {
          idleLogs.push(message.text);
          if (idleLogs.length > 100) idleLogs.shift();
        }
      } else if (message.type === 'result' || message.type === 'failed') {
        if (!current || message.run !== current.id) throw new Error('Unexpected script result');
        const run = current;
        current = undefined;
        listeners = message.listeners;
        const outcome = { ...stats(run), listeners, pending: message.pending };
        if (message.type === 'failed') run.reject(Object.assign(new Error(String(message.message).slice(0, 4096)), outcome));
        else run.resolve({ value: JSON.parse(message.payload), ...outcome });
      } else if (message.type === 'quiet') {
        listeners = {};
        close(new Error('No listeners remain'));
      } else if (message.type === 'error') {
        close(new Error(String(message.message).slice(0, 4096)));
      } else throw new Error('Invalid script worker message');
    } catch (error) { close(error); }
  });
  await opened;

  return {
    signal: controller.signal,
    /** Resolves with the error that ended the context once its worker is gone. */
    ended,
    get listeners() { return listeners; },
    get running() { return !!current; },
    get closed() { return closed; },
    close,
    takeIdleLogs() { const logs = idleLogs; idleLogs = []; return logs; },
    run({ source, args = null, maxOutputBytes = 64 * 1024 }) {
      if (closed) return Promise.reject(closed);
      if (current) return Promise.reject(new Error('A script is already running in this context'));
      if (typeof source !== 'string' || Buffer.byteLength(source) > 256 * 1024)
        return Promise.reject(new Error('Script source must be a string of at most 256 KiB'));
      if (!Number.isSafeInteger(maxOutputBytes) || maxOutputBytes < 1 || maxOutputBytes > 1024 * 1024)
        return Promise.reject(new Error('Invalid maxOutputBytes'));
      return new Promise((resolve, reject) => {
        current = { id: ++runs, resolve, reject, logs: [], requests: 0, completedRequests: 0, started: performance.now() };
        worker.postMessage({ type: 'run', id: current.id, source, args: JSON.stringify(args), maxOutputBytes });
      });
    },
  };
}
