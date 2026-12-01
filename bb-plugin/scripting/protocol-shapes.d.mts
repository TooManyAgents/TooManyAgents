type Slot = { itemCount: number; [key: string]: unknown };
type MetadataEntry = { key: number; type: string; value: unknown };
export function createShapes(registries: { items: (string | null)[]; references?: Record<string, (string | null)[]> }): {
  slot(stack: unknown): Slot;
  stack(slot: unknown): Record<string, unknown>;
  metadata(values: [key: number, type: string, value: unknown][]): MetadataEntry[];
};
