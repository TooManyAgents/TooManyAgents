// Our registrations only. Guest item IDs are stable extensions of the pinned vanilla table;
// native IDs are mapped by full resource name by item-wire.mjs.
export function ownItems(vanilla) {
  const first = Math.max(...vanilla.map(item => item.id)) + 1;
  return [['screen', 'Screen', 64], ['station', 'Station', 64], ['project_block', 'Project', 64], ['summoning_rod', 'Summoning Rod', 1], ['ward', 'Ward', 64]]
    .map(([name, displayName, stackSize], index) => ({ id: first + index, name: `too_many_agents:${name}`, stackSize, displayName }));
}

// Our blocks use the native state IDs, properties and per-state collision boxes observed at script begin.
export function withOwnBlocks(data, observed) {
  const names = new Set(['too_many_agents:station', 'too_many_agents:project_block', 'too_many_agents:ward']);
  if (!Array.isArray(observed) || observed.length !== names.size) throw new Error('Missing native station block registry');
  const blocksArray = data.blocksArray.slice();
  const shapes = { ...data.blockCollisionShapes.shapes };
  const blocks = { ...data.blockCollisionShapes.blocks };
  let nextShape = Math.max(...Object.keys(shapes).map(Number)) + 1;
  for (const row of observed) {
    const ids = [row.id, row.minStateId, row.maxStateId, row.defaultState];
    if (!names.delete(row.name) || ids.some(id => !Number.isInteger(id) || id < 0)
      || row.maxStateId < row.minStateId || row.defaultState < row.minStateId || row.defaultState > row.maxStateId
      || !Array.isArray(row.states) || !Array.isArray(row.shapes) || row.shapes.length !== row.maxStateId - row.minStateId + 1
      || row.states.reduce((count, state) => count * state.num_values, 1) !== row.shapes.length
      || blocksArray.some(block => block.id === row.id
        || row.minStateId <= block.maxStateId && row.maxStateId >= block.minStateId))
      throw new Error('Invalid native station block registry');
    const item = data.itemsArray.find(item => item.name === row.name);
    blocks[row.name] = row.shapes.map(boxes => {
      shapes[nextShape] = boxes;
      return nextShape++;
    });
    blocksArray.push({
      id: row.id, name: row.name, displayName: item.displayName, hardness: row.hardness,
      minStateId: row.minStateId, maxStateId: row.maxStateId, defaultState: row.defaultState,
      states: row.states, drops: [item.id], diggable: true, material: 'mineable/pickaxe',
      transparent: true, filterLight: 0, emitLight: 0, boundingBox: 'block', stackSize: 64,
    });
  }
  return { ...data, blocksArray, blockCollisionShapes: { shapes, blocks } };
}
