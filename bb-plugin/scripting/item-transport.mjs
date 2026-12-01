// Items and metadata cross from host to guest as fully tagged trees, which cannot collide with strings, arrays, objects
// or NBT keys, so undefined fields, -0 and longs survive. Both functions are self-contained: the guest build emits their
// source into a virtual module. JS numbers cannot retain NaN payload bit patterns.
export function encodeItemTransport (value) {
  let nodes = 0;
  const ancestors = new Set();
  function visit (value, depth) {
    if (++nodes > 200000 || depth > 128) throw new Error('Item transport exceeds bounds');
    if (value === undefined) return ['u'];
    if (value === null) return ['null'];
    if (typeof value === 'boolean') return ['b', value];
    if (typeof value === 'string') return ['s', value];
    if (typeof value === 'number') return ['n', Number.isNaN(value) ? 'NaN' : value === Infinity ? '+Infinity' : value === -Infinity ? '-Infinity' : Object.is(value, -0) ? '-0' : value];
    if (typeof value !== 'object' || ancestors.has(value)) throw new Error('Unsupported or cyclic item transport value');
    if (Array.isArray(value) && value.length === 2 && typeof value.valueOf() === 'bigint') {
      if (!value.every(word => Number.isInteger(word) && word >= -2147483648 && word <= 2147483647)) throw new Error('Invalid signed long');
      return ['i64', value[0], value[1]];
    }
    ancestors.add(value);
    try {
      return Array.isArray(value) ? ['a', value.map(child => visit(child, depth + 1))]
        : ['o', Object.keys(value).map(key => [key, visit(value[key], depth + 1)])];
    } finally { ancestors.delete(value); }
  }
  return ['item-wire-v1', visit(value, 0)];
}

export function decodeItemTransport (encoded) {
  // Same observable arithmetic/string behavior as protodef's SignedBigInt.
  class SignedBigInt extends Array {
    valueOf () {
      // QuickJS 0.32.0's bundled runtime mishandles asUintN(32, -1n).
      const bits = ((BigInt(this[0]) << 32n) | (BigInt(this[1]) & 0xffffffffn)) & 0xffffffffffffffffn;
      return (bits & 0x8000000000000000n) ? bits - 0x10000000000000000n : bits;
    }
    toString () { return this.valueOf().toString(); }
    [Symbol.for('nodejs.util.inspect.custom')] () { return this.valueOf(); }
  }
  if (!Array.isArray(encoded) || encoded.length !== 2 || encoded[0] !== 'item-wire-v1') throw new Error('Invalid item transport envelope');
  let nodes = 0;
  function visit (node, depth) {
    if (++nodes > 200000 || depth > 128) throw new Error('Item transport exceeds bounds');
    if (!Array.isArray(node)) throw new Error('Invalid item transport node');
    const [tag, value] = node;
    if (tag === 'u' && node.length === 1) return undefined;
    if (tag === 'null' && node.length === 1) return null;
    if (tag === 'b' && node.length === 2 && typeof value === 'boolean') return value;
    if (tag === 's' && node.length === 2 && typeof value === 'string') return value;
    if (tag === 'n' && node.length === 2) {
      if (typeof value === 'number' && Number.isFinite(value)) return value;
      if (value === 'NaN') return NaN;
      if (value === '+Infinity') return Infinity;
      if (value === '-Infinity') return -Infinity;
      if (value === '-0') return -0;
    }
    if (tag === 'i64' && node.length === 3 && node.slice(1).every(word => Number.isInteger(word) && word >= -2147483648 && word <= 2147483647)) return new SignedBigInt(node[1], node[2]);
    if (tag === 'a' && node.length === 2 && Array.isArray(value)) return value.map(child => visit(child, depth + 1));
    if (tag === 'o' && node.length === 2 && Array.isArray(value)) {
      const result = {};
      for (const pair of value) {
        if (!Array.isArray(pair) || pair.length !== 2 || typeof pair[0] !== 'string' || Object.hasOwn(result, pair[0])) throw new Error('Invalid item transport property');
        Object.defineProperty(result, pair[0], { value: visit(pair[1], depth + 1), enumerable: true, writable: true, configurable: true });
      }
      return result;
    }
    throw new Error('Invalid item transport node');
  }
  return visit(encoded[1], 0);
}
