declare function __mcRequest(operation: string, payload: string): Promise<string>;
declare function __mcFault(event: string, error: unknown): void;
declare function __mcLooking(): boolean;
declare module 'minecraft-version-data' {
  const data: import('./registry-data.mjs').VersionData;
  export default data;
}
declare module 'minecraft-item-transport' {
  export const decodeItemTransport: typeof import('./item-wire.mjs').decodeItemTransport;
  export const encodeItemTransport: typeof import('./item-wire.mjs').encodeItemTransport;
}
declare module 'mojangson' {
  export function parse(input: string): unknown;
  export function stringify(tag: unknown): string;
}
declare module 'buffer/' {
  export { Buffer } from 'node:buffer';
}
