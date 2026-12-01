type ItemTransport = null | boolean | number | string | ItemTransport[] | { [key: string]: ItemTransport };
export function encodeItemTransport(value: unknown): ItemTransport;
export function decodeItemTransport(value: unknown): unknown;
