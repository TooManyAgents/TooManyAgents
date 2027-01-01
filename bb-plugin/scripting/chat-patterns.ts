import type { Bot } from './api/index.js';

type Pattern = { name: string; values: RegExp[]; repeat: boolean; parse: boolean; position: number; matches: string[]; captures: string[][] };
function match(pattern: RegExp, message: string) {
  const previous = pattern.lastIndex;
  try {
    pattern.lastIndex = 0;
    return pattern.exec(message);
  } finally { pattern.lastIndex = previous; }
}

// Returns the dispatcher the caller invokes once per received message string.
export function installChatPatterns(bot: Bot, emit: (event: string, ...args: unknown[]) => unknown) {
  const patterns = new Map<number, Pattern>();
  const waiters = new Set<(message: string) => void>();
  let nextId = 0;
  // Documented inspection view; registration stays with add/removeChatPattern.
  const chatPatterns = () => [...patterns.values()].flatMap(({ name, values }) => values.map(pattern => ({ pattern, type: name })));
  Object.defineProperty(bot, 'chatPatterns', { enumerable: true, get: chatPatterns });
  function register(name: string, values: RegExp[], { repeat = true, parse = false }: { repeat?: boolean; parse?: boolean } = {}) {
    if (!Array.isArray(values) || !values.length || !values.every(value => value instanceof RegExp))
      throw new TypeError('Pattern parameter should be a nonempty array of RegExp');
    const id = nextId++;
    patterns.set(id, { name, values: values.slice(), repeat, parse, position: 0, matches: [], captures: [] });
    return id;
  }
  const addChatPatternSet: Bot['addChatPatternSet'] = (name, values, options) => register(name, values, options);
  const addChatPattern: Bot['addChatPattern'] = (name, pattern, options) => register(name, [pattern], options);
  const removeChatPattern: Bot['removeChatPattern'] = name => {
    if (typeof name === 'number') patterns.delete(name);
    else for (const [id, pattern] of patterns) if (pattern.name === name) patterns.delete(id);
  };
  const awaitMessage: Bot['awaitMessage'] = (...args) => {
    const timeout = typeof args.at(-1) === 'number' ? args.pop() as number : 20000;
    const wanted = args.flatMap(value => value);
    return new Promise<string>((resolve, reject) => {
      const waiter = (message: string) => {
        if (!wanted.some(value => value instanceof RegExp ? match(value, message) : value === message)) return;
        clearTimeout(timer);
        waiters.delete(waiter);
        resolve(message);
      };
      const timer = setTimeout(() => {
        waiters.delete(waiter);
        reject(new Error(`Timeout waiting for message after ${timeout}ms`));
      }, timeout);
      waiters.add(waiter);
    });
  };
  const methods = { addChatPatternSet, addChatPattern, removeChatPattern, awaitMessage, get chatPatterns() { return chatPatterns(); } } satisfies Pick<Bot, 'addChatPatternSet' | 'addChatPattern' | 'removeChatPattern' | 'awaitMessage' | 'chatPatterns'>;
  Object.assign(bot, { addChatPatternSet, addChatPattern, removeChatPattern, awaitMessage });
  function dispatchMessage(message: string) {
    const emissions: [string, string[] | string[][]][] = [];
    for (const [id, pattern] of [...patterns]) {
      if (patterns.get(id) !== pattern) continue;
      const found = match(pattern.values[pattern.position], message);
      if (!found) continue;
      pattern.matches.push(message);
      pattern.captures.push(found.slice(1));
      if (++pattern.position < pattern.values.length) continue;
      const { matches, captures } = pattern;
      // Retire this match before calling user listeners, which may reenter.
      if (pattern.repeat) {
        pattern.position = 0;
        pattern.matches = []; pattern.captures = [];
      } else patterns.delete(id);
      emissions.push([`chat:${pattern.name}`, pattern.parse ? captures : matches]);
    }
    // Every pattern consumes this message before listeners can emit another one.
    for (const event of emissions) emit(...event);
    for (const waiter of [...waiters]) waiter(message);
  }
  return { dispatchMessage, methods, awaiting: () => waiters.size > 0 };
}
