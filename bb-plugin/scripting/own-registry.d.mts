import type { VersionData } from './registry-data.mjs';
export function ownItems(vanilla: { id: number }[]): { id: number; name: string; displayName: string; stackSize: number }[];
export function extraItems(guest: { id: number; name: string }[], nativeNames: unknown, stackSizes?: unknown): { id: number; name: string; displayName: string; stackSize: number }[];
export function withOwnBlocks(data: VersionData, observed: unknown, nativeItems: unknown, stackSizes: unknown): VersionData;
