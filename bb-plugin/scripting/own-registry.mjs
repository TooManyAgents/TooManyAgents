// Our registrations only. Guest item IDs are stable extensions of the pinned vanilla table;
// native IDs are mapped by full resource name by item-wire.mjs.
export function ownItems(vanilla) {
  const first = Math.max(...vanilla.map(item => item.id)) + 1;
  return [['screen', 'Screen', 64], ['station', 'Station', 64], ['project_block', 'Project', 64], ['summoning_bow', 'Soul Bow', 1], ['guardian_ward', 'Guardian Ward', 64], ['spawn_bow', 'Spawn Bow', 1]]
    .map(([name, displayName, stackSize], index) => ({ id: first + index, name: `too_many_agents:${name}`, stackSize, displayName }));
}

// Other mods' items, such as those KubeJS scripts add: guest IDs follow ours in native order, so host and guest agree.
// stackSizes is by native ID, as nativeNames is.
export function extraItems(guest, nativeNames, stackSizes) {
  const known = new Set(guest.map(item => item.name.includes(':') ? item.name : `minecraft:${item.name}`));
  let next = Math.max(...guest.map(item => item.id)) + 1;
  const extra = [];
  (Array.isArray(nativeNames) ? nativeNames : []).forEach((name, nativeId) => {
    if (typeof name !== 'string' || known.has(name)) return;
    const stackSize = Array.isArray(stackSizes) && Number.isInteger(stackSizes[nativeId]) && stackSizes[nativeId] > 0 ? stackSizes[nativeId] : 64;
    extra.push({ id: next++, name, stackSize,
      displayName: name.replace(/^.*:/, '').split('_').map(word => word.charAt(0).toUpperCase() + word.slice(1)).join(' ') });
  });
  return extra;
}

// Blocks beyond vanilla, ours and other mods', use the native state IDs, properties and per-state collision boxes observed at script begin.
// The game lists them in ID order, each block's states after the last's. One that doesn't fit is left out, unless it is ours.
export function withOwnBlocks(data, observed, nativeItems, stackSizes) {
  const names = new Set(['too_many_agents:station', 'too_many_agents:project_block', 'too_many_agents:guardian_ward']);
  if (!Array.isArray(observed) || observed.length < names.size) throw new Error('Missing native station block registry');
  const extra = extraItems(data.itemsArray, nativeItems, stackSizes);
  const itemsArray = [...data.itemsArray, ...extra];
  const items = new Map(itemsArray.map(item => [item.name, item]));
  const guessed = new Set(extra);
  const blocksArray = data.blocksArray.slice();
  const blockIds = new Set(blocksArray.map(block => block.id));
  let lastState = Math.max(...blocksArray.map(block => block.maxStateId));
  const shapes = { ...data.blockCollisionShapes.shapes };
  const blocks = { ...data.blockCollisionShapes.blocks };
  let nextShape = Math.max(...Object.keys(shapes).map(Number)) + 1;
  for (const row of observed) {
    const ids = [row?.id, row?.minStateId, row?.maxStateId, row?.defaultState];
    if (typeof row?.name !== 'string' || ids.some(id => !Number.isInteger(id) || id < 0)
      || row.maxStateId < row.minStateId || row.defaultState < row.minStateId || row.defaultState > row.maxStateId
      || !Array.isArray(row.states) || !Array.isArray(row.shapes) || row.shapes.length !== row.maxStateId - row.minStateId + 1
      || row.states.reduce((count, state) => count * state.num_values, 1) !== row.shapes.length
      || blockIds.has(row.id) || row.minStateId <= lastState) {
      if (names.has(row?.name)) throw new Error('Invalid native station block registry');
      continue;
    }
    names.delete(row.name);
    blockIds.add(row.id);
    lastState = row.maxStateId;
    const item = items.get(row.name);
    if (guessed.has(item) && typeof row.displayName === 'string') item.displayName = row.displayName;
    blocks[row.name] = row.shapes.map(boxes => {
      shapes[nextShape] = boxes;
      return nextShape++;
    });
    blocksArray.push({
      id: row.id, name: row.name, displayName: typeof row.displayName === 'string' ? row.displayName : item?.displayName, hardness: row.hardness,
      minStateId: row.minStateId, maxStateId: row.maxStateId, defaultState: row.defaultState,
      states: row.states, drops: item ? [item.id] : [], diggable: true, material: 'mineable/pickaxe',
      transparent: true, filterLight: 0, emitLight: 0, boundingBox: 'block', stackSize: item?.stackSize ?? 64,
    });
  }
  if (names.size) throw new Error('Missing native station block registry');
  return { ...data, blocksArray, itemsArray, blockCollisionShapes: { shapes, blocks } };
}
