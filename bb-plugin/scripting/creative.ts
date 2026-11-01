import type { Bot, Item } from './api/index.js';
import type { ItemClass } from './items.js';
import type { InventoryIO } from './books.js';
import { toNotch } from './items.js';
// Creative inventory API adapted to authoritative native slots.
import { encodeItemTransport } from 'minecraft-item-transport';

export function installCreativeInventory(bot: Bot, io: InventoryIO, Item: ItemClass) {
  const requireValue: InventoryIO['requireValue'] = io.requireValue;
  function prepare(slot: number, item: Item | null, waitTimeout: number) {
    requireValue(Number.isInteger(slot) && slot >= 1 && slot <= 45,
      'InvalidCreativeSlot', 'Creative writes require inventory slots 1..45; slot 0 is a native result');
    requireValue(Number.isFinite(waitTimeout) && waitTimeout >= 0, 'InvalidTimeout', 'waitTimeout must be nonnegative');
    requireValue(item == null || item instanceof Item, 'InvalidItem', 'Expected an Item or null');
    // Capture caller values before queuing. Mutating the Item later cannot change this request.
    return { slot, item: encodeItemTransport(toNotch(item)) };
  }
  async function write(ctx: Parameters<InventoryIO['check']>[0], value: ReturnType<typeof prepare>) {
    io.check(ctx);
    requireValue(bot.game.gameMode === 'creative', 'CreativeRequired', 'Creative mode is required');
    await io.send({ type: 'creative_slot', menuId: ctx.id, generation: ctx.generation, ...value });
    io.check(ctx);
  }
  const creative: Pick<Bot['creative'], 'setInventorySlot' | 'clearInventory'> = {
    async setInventorySlot(slot, item, waitTimeout = 400) {
      const value = prepare(slot, item, waitTimeout);
      await io.queueWindow(io.current(), ctx => write(ctx, value));
    },
    async clearInventory() {
      await io.queueWindow(io.current(), async ctx => {
        const slots = bot.inventory.slots.flatMap((item, slot) => item && slot > 0 ? [slot] : []);
        let completedSlots = 0;
        try {
          for (const slot of slots) { await write(ctx, prepare(slot, null, 0)); completedSlots++; }
        } catch (error) { (error as Error & { completedSlots?: number }).completedSlots = completedSlots; throw error; }
      });
    },
  };
  Object.assign(bot, { creative });
  return { creative };
}
