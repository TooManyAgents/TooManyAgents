declare function __mcRequest(operation: string, payload: string): Promise<string>;
declare function __mcFault(event: string, error: unknown): void;
declare function __mcBytes(base64: string): ArrayBuffer;
declare function __mcLooking(refusal?: string): boolean;
// This game's tables, which the worker parses before the library loads.
declare const __mcGameData: import('./registry-data.mjs').VersionData;
declare module 'minecraft-item-transport' {
  export const decodeItemTransport: typeof import('./item-transport.mjs').decodeItemTransport;
  export const encodeItemTransport: typeof import('./item-transport.mjs').encodeItemTransport;
}
declare module 'mojangson' {
  export function parse(input: string): unknown;
  export function stringify(tag: unknown): string;
}
declare module 'buffer/' {
  export { Buffer } from 'node:buffer';
}
