import { Vec3 } from 'vec3';
import type { Bot, BuildTarget, Schematic, SchematicSource } from './api/index.js';

type Point = [number, number, number];
type Request = <T>(operation: string, value: unknown) => Promise<T>;
type Action = (args: object) => Promise<{ result?: unknown }>;

// Plans live in Java for the script's lifetime; scripts hold a summary that remembers its id.
export function installBuilding(request: Request, action: Action) {
  type Cells = [number, number, number, string][];
  const ids = new WeakMap<Schematic, string>();
  const byId = new Map<string, Schematic>();
  // Plans from block lists, which the game may drop to make room: their rows, to load them again.
  const lists = new WeakMap<Schematic, Cells>();
  // Files by path and block lists by content, so building again doesn't load the plan again.
  const bySource = new Map<string, Schematic>();
  const vec = ([x, y, z]: Point) => new Vec3(x, y, z);

  const isPoint = (point: Vec3) => !!point && [point.x, point.y, point.z].every(Number.isFinite);

  async function load(source: SchematicSource): Promise<Schematic> {
    if (Array.isArray(source)) {
      if (!source.length || source.some(row => !Array.isArray(row) || row.length !== 4 || !row.slice(0, 3).every(Number.isSafeInteger) || typeof row[3] !== 'string'))
        throw new TypeError("Expected a file path, a box, or blocks as [x, y, z, 'block[state]'] rows with whole-number coordinates");
    } else if (typeof source !== 'string' && (!source || !isPoint(source.from) || !isPoint(source.to)))
      throw new TypeError("Expected a file path, blocks as [x, y, z, 'block[state]'] rows (the array itself), or a box as { from: Vec3, to: Vec3 }");
    const key = typeof source === 'string' ? source : Array.isArray(source) ? JSON.stringify(source) : undefined;
    const known = key === undefined ? undefined : bySource.get(key);
    if (known && ids.has(known)) return known;
    const reply = await request<{ id: string; size: Point; blocks: number; materials: Record<string, number>; unknown: string[]; unseen: number; dropped?: string }>('schematic',
      typeof source === 'string' ? { path: source } : Array.isArray(source) ? { blocks: source }
        : { from: { x: source.from.x, y: source.from.y, z: source.from.z }, to: { x: source.to.x, y: source.to.y, z: source.to.z } });
    // A list loaded again keeps its plan, so a script's handle to it stays good.
    const plan: Schematic = known ?? { size: vec(reply.size), blocks: reply.blocks, materials: reply.materials, unknown: reply.unknown, unseen: reply.unseen };
    ids.set(plan, reply.id);
    byId.set(reply.id, plan);
    if (Array.isArray(source)) lists.set(plan, source.map(row => [...row] as Cells[number]));
    if (key !== undefined) bySource.set(key, plan);
    // The game made room by dropping the script's oldest block list: it loads again when next used.
    const dropped = reply.dropped && byId.get(reply.dropped);
    if (dropped) { ids.delete(dropped); byId.delete(reply.dropped!); }
    return plan;
  }

  const loaded = async (plan: Schematic | SchematicSource) => ids.has(plan as Schematic) ? plan as Schematic
    : lists.has(plan as Schematic) ? load(lists.get(plan as Schematic)!) : load(plan as SchematicSource);

  async function save(path: string, plan: Schematic | SchematicSource) {
    if (typeof path !== 'string' || !path) throw new TypeError('Expected a file path to save to');
    await request('saveSchematic', { path, schematic: ids.get(await loaded(plan)) });
  }

  const schematic = Object.assign(load, { save });

  // The target as the game takes it, loading the plan if needed.
  async function placement(target: BuildTarget | Cells) {
    // Cells of your own build where they are.
    if (Array.isArray(target)) {
      const cells = target, origin: Point = [Infinity, Infinity, Infinity];
      await loaded(cells); // Checks the rows first.
      // A loop, since spreading a long list into Math.min overflows the engine's argument limit.
      for (const cell of cells) for (const axis of [0, 1, 2]) origin[axis] = Math.min(origin[axis], cell[axis] as number);
      target = { schematic: cells, origin: vec(origin) };
    }
    if (!target || typeof target !== 'object') throw new TypeError('Expected a target: { schematic, origin, rotation?, mirror?, ignoreAir? }');
    const known = ['schematic', 'origin', 'rotation', 'mirror', 'ignoreAir'];
    const unknown = Object.keys(target).filter(key => !known.includes(key));
    if (unknown.length) throw new TypeError(`Unknown target option ${unknown.join(', ')}; options are ${known.join(', ')}`);
    const { origin } = target;
    if (!origin || ![origin.x, origin.y, origin.z].every(Number.isFinite)) throw new TypeError('target.origin must be a Vec3');
    const id = ids.get(await loaded(target.schematic));
    return { schematic: id, origin: { x: Math.floor(origin.x), y: Math.floor(origin.y), z: Math.floor(origin.z) },
      rotation: target.rotation ?? 0, mirror: target.mirror, ignoreAir: target.ignoreAir ?? false };
  }
  // A plan for the camera, drawn alone: a target's turn and mirror apply, its origin doesn't.
  async function view(plan: BuildTarget | Schematic | SchematicSource) {
    if (!plan || typeof plan !== 'object' || Array.isArray(plan) || !('schematic' in plan)) return { schematic: ids.get(await loaded(plan)) };
    const { origin: _, ignoreAir: __, ...alone } = await placement({ ...plan, origin: new Vec3(0, 0, 0) });
    return alone;
  }

  type Rows = Record<string, { at: Point; has?: string; wants: string }[]>;
  const atVec = (examples: Rows) => Object.fromEntries(Object.entries(examples).map(([kind, rows]) => [kind, rows.map(row => ({ ...row, at: vec(row.at) }))]));

  async function diff(target: BuildTarget | Cells) {
    const reply = await request<Record<string, unknown> & { size: Point; origin: Point; examples: Rows }>('diff', await placement(target));
    return { ...reply, size: vec(reply.size), origin: vec(reply.origin), examples: atVec(reply.examples) } as unknown as Awaited<ReturnType<Bot['diff']>>;
  }

  async function build(target: BuildTarget | Cells, options: { clear?: 'none' | 'replaceable' | 'all' } = {}) {
    const unknown = Object.keys(options).filter(key => key !== 'clear');
    if (unknown.length) throw new TypeError(`Unknown build option ${unknown.join(', ')}; the option is clear`);
    const reply = (await action({ type: 'build', ...await placement(target), ...(options.clear ? { clear: options.clear } : {}) })).result as
      Record<string, unknown> & { examples: Rows };
    return { ...reply, examples: atVec(reply.examples) } as unknown as Awaited<ReturnType<Bot['build']>>;
  }

  return { methods: { schematic, diff, build } satisfies Pick<Bot, 'schematic' | 'diff' | 'build'>, view };
}
