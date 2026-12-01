// Runs before an area's cases in one minecraft_run script, inside a function of its own so it can shadow the
// script's globals, which it finds in __raw. The runner puts __schema (from api.mjs) and __ids above it, and the
// area file and `return await __main(args)` below it.
//
// bot and the other globals are shadowed by recording proxies: every member a case reads or calls on an API object,
// and every event a listener of its receives, is noted, so a case can only claim ids it really exercised.
const __touched = new Set();
const __targets = new WeakMap();   // proxy -> original
const __proxies = new WeakMap();   // original -> proxy, by type
const __listeners = new WeakMap(); // listener -> its recording wrapper

// Schema lookups by own key only: a member named toString must not find Object.prototype's.
const __get = (object, key) => object && Object.hasOwn(object, key) ? object[key] : undefined;
function __owner(owner, key) {
  for (let at = owner; at; at = __get(__schema, at)?.x) if (__get(__get(__schema, at)?.m, key) !== undefined) return at;
  return owner;
}
const __type = (owner, key) => __get(__get(__schema, __owner(owner, key))?.m, key);
function __note(owner, key, argc) {
  const at = __owner(owner, key);
  const overloads = __get(__get(__schema, at)?.o, key);
  if (overloads && argc !== undefined) {
    const params = overloads.find(p => p.length === argc) ?? overloads.find(p => p.length >= argc) ?? overloads.at(-1);
    __touched.add(`${at === '' ? '' : at + '.'}${key}(${params.join(', ')})`);
  } else if (!overloads) __touched.add(`${at}.${key}`);
}
function __unwrap(value) {
  if (value && typeof value === 'object' || typeof value === 'function') {
    if (__targets.has(value)) return __targets.get(value);
    if (Array.isArray(value) && value.some(v => __targets.has(v))) return value.map(__unwrap);
    if (value && Object.getPrototypeOf(value) === Object.prototype && Object.values(value).some(v => __targets.has(v)))
      return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, __unwrap(v)]));
  }
  return value;
}
function __wrap(value, type) {
  if (!type || value === null || (typeof value !== 'object' && typeof value !== 'function')) return value;
  if (typeof value.then === 'function' && !__targets.has(value)) return value.then(v => __wrap(v, type));
  if (__targets.has(value)) return value;
  let byType = __proxies.get(value);
  if (byType?.[type]) return byType[type];
  const many = type.startsWith('*');
  const proxy = __shadow(value, key => {
    const raw = Reflect.get(value, key, value);
    if (typeof key === 'symbol' || key.startsWith('_')) return raw;
    if (many) return raw && typeof raw === 'object' ? __wrap(raw, type.slice(1)) : raw;
    // A callable with members of its own (bot.schematic and its save) is wrapped as an object that can be called.
    if (typeof raw !== 'function' || __get(__get(__schema, __type(type, key)), 'c') !== undefined) { __note(type, key); return __wrap(raw, __type(type, key)); }
    return (...args) => {
      __note(type, key, args.length);
      if (key === 'on' || key === 'once' || key === 'off' || key === 'removeListener') args[1] = __listener(type, args[0], args[1], key);
      return __wrap(raw.apply(value, args.map(__unwrap)), __type(type, key));
    };
  }, __get(__get(__schema, type), 'c'));
  __proxies.set(value, { ...byType, [type]: proxy });
  __targets.set(proxy, value);
  return proxy;
}
// A proxy that reads through get and otherwise acts as value. Its target is a stand-in, so it may return proxies even
// for value's frozen properties, which a proxy of value itself must return unchanged. Calling it returns the type returns.
function __shadow(value, get, returns) {
  const standIn = Array.isArray(value) ? [] : typeof value === 'function' ? function () {} : {};
  return new Proxy(standIn, {
    get: (_, key) => get(key),
    set: (_, key, next) => Reflect.set(value, key, next),
    has: (_, key) => key in value,
    ownKeys: () => Reflect.ownKeys(value),
    getOwnPropertyDescriptor(_, key) {
      const descriptor = Reflect.getOwnPropertyDescriptor(value, key);
      if (descriptor && !Reflect.getOwnPropertyDescriptor(standIn, key)) descriptor.configurable = true;
      return descriptor;
    },
    getPrototypeOf: () => Object.getPrototypeOf(value),
    apply: (_, self, args) => __wrap(Reflect.apply(value, __unwrap(self), args.map(__unwrap)), returns),
  });
}
// A listener that notes its event each time it fires and gets its arguments as recording proxies.
function __listener(owner, event, listener, how) {
  if (typeof listener !== 'function') return listener;
  if (how === 'off' || how === 'removeListener') return __listeners.get(listener) ?? listener;
  const name = String(event).startsWith('chat:') ? 'chat:*' : String(event);
  let at = owner;
  while (__get(__schema, at)?.x && !__get(__schema[at].e, name)) at = __schema[at].x;
  const types = __get(__get(__schema, at)?.e, name) ?? [];
  const wrapped = (...args) => { __touched.add(`${at}.event:${name}`); return listener(...args.map((v, i) => __wrap(v, types[i]))); };
  __listeners.set(listener, wrapped);
  return wrapped;
}
function __global(name, value, type) {
  return new Proxy(value, {
    get(target, key) {
      if (typeof key === 'string' && `${name}.${key}` in __idSet) __touched.add(`${name}.${key}`);
      const raw = Reflect.get(target, key, target);
      return typeof raw === 'function' && type ? (...args) => __wrap(raw.apply(target, args), type) : raw;
    },
    apply(target, self, args) { __touched.add(name); return __wrap(Reflect.apply(target, self, args), type); },
    construct(target, args) { __touched.add(name); return __wrap(Reflect.construct(target, args), type); },
  });
}
const __idSet = Object.fromEntries(__ids.map(id => [id, true]));
const bot = __wrap(__raw.bot, 'bot');
const Vec3 = __global('Vec3', __raw.Vec3, '');
const Item = __global('Item', __raw.Item, 'Item');
const ChatMessage = __global('ChatMessage', __raw.ChatMessage, 'ChatMessage');
const MessageBuilder = __global('MessageBuilder', __raw.MessageBuilder, 'MessageBuilder');
const fs = new Proxy(__wrap(__raw.fs, 'Files'), { get(target, key) { __touched.add('fs'); return target[key]; } });

// For cases: the area's origin, positions relative to it, and command coordinates.
const origin = new __raw.Vec3(...args.origin);
const at = (dx = 0, dy = 0, dz = 0) => origin.offset(dx, dy, dz);
const rel = position => { const p = position.floored().minus(origin); return [p.x, p.y, p.z]; };
const xyz = position => { const p = position.floored(); return `${p.x} ${p.y} ${p.z}`; };

// The first time event fires (and where, given its listener's arguments, holds) within ms: resolves with those arguments.
function nextEvent(event, { ms = 5000, where = () => true, emitter = bot } = {}) {
  return new Promise((resolve, reject) => {
    const listener = (...values) => {
      if (!where(...values)) return;
      clearTimeout(timer); emitter.off(event, listener); resolve(values);
    };
    const timer = setTimeout(() => { emitter.off(event, listener); reject(new Error(`${event} did not fire within ${ms} ms`)); }, ms);
    emitter.on(event, listener);
  });
}

const __cases = [];
let __area = {};
/** The area's arena and how it starts: { origin: [x, y, z], mode, setup: [commands relative to origin], deadline: seconds per case }. */
function area(options) { __area = options; }
/** A case: test(name, covers, [options,] async t => facts). options.setup runs commands relative to origin first. */
function test(name, covers, options, run) {
  if (typeof options === 'function') { run = options; options = {}; }
  __cases.push({ name, covers, setup: options.setup ?? [], run });
}

async function __main({ list, only }) {
  if (list) return { area: __area, cases: __cases.map(({ name, covers, setup }) => ({ name, covers, setup })) };
  const found = __cases.find(c => c.name === only);
  if (!found) throw new Error(`No case named ${only}`);
  const oracles = [];
  const t = {
    /** After the case, the runner runs command (relative to origin) and checks its result: true succeeds, false fails, a number is its result. */
    oracle(command, expect = true) { oracles.push([command, expect]); },
  };
  let facts, error = null;
  try { facts = await found.run(t); }
  catch (e) { error = { name: e?.name ?? 'Error', code: e?.code ?? null, message: String(e?.message ?? e) }; }
  return { facts: facts ?? null, error, oracles, touched: [...__touched] };
}
