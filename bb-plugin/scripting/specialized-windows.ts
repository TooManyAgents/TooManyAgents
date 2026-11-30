import { emitWindow } from './windows.js';
import type { Block, Item, Window, Trade, Furnace, Anvil, EnchantmentTable, Villager, Bot } from './api/index.js';
import type { StackObservation } from './frame.js';
import type { Context, Transfer } from './inventory.js';

type SpecializedWindow = Window & Partial<Furnace & Anvil & EnchantmentTable> & {
  trades?: Trade[] | null; selectedTrade?: Trade | null;
  trade?: Villager['trade'];
};
type FurnaceMetrics = Pick<Furnace, 'fuel' | 'fuelSeconds' | 'progress' | 'progressSeconds' | 'totalProgress'>;
type FurnaceMethods = Omit<Furnace, keyof Window | keyof FurnaceMetrics>;
// ready: the game's offers or trades are known; offered: an enchanting table offers something.
type State = { ready: boolean; offered?: boolean; properties?: number[] };

type Offer = {
  baseCostA: StackObservation | Item | null; costA: StackObservation | Item | null; costB: StackObservation | Item | null; result: StackObservation | Item | null;
  outOfStock: boolean; uses: number; maxUses: number; demand: number; specialPrice: number;
  priceMultiplier: number; xp: number; rewardExp: boolean;
};
export type MerchantMenuData = { offers?: Offer[]; selectedTrade: number };
type Menu = { properties?: number[]; merchant?: MerchantMenuData; buttons?: Window['buttons'] };
type IO = {
  queueWindow<T>(window: Window, work: (ctx: Context) => Promise<T>): Promise<T>;
  check(ctx: Context): unknown; send(request: Record<string, unknown>): Promise<unknown>;
  pickup(ctx: Context, slot: number): Promise<unknown>; storeCursor(ctx: Context, start: number, end: number): Promise<unknown>;
  reserveCursor(ctx: Context, slots?: number[]): Promise<unknown>;
  transfer(ctx: Context, options: Transfer): Promise<void>;
  move(ctx: Context, source: number, destination: number): Promise<void>;
  sourceSlot(ctx: Context, item: Item): number;
  recover<T>(ctx: Context, work: () => Promise<T>, source: () => number): Promise<T>;
  requireValue: (test: unknown, code: string, message: string) => asserts test;
  sameStack(a: Item | null | undefined, b: Item | null | undefined): unknown;
  isKnownActionError(error: unknown): boolean; decodeItem?: (entry: StackObservation | null) => Item | null; assertReady(): void;
};

// This adapter shares inventory's whole-operation queue and native cursor.
export function installSpecializedWindows(bot: Bot, io: IO) {
  const { queueWindow, check, send, pickup, storeCursor, reserveCursor, transfer, move, sourceSlot, recover,
    requireValue, sameStack, isKnownActionError, decodeItem, assertReady } = io;
  const need: IO['requireValue'] = requireValue;
  const windows = new WeakMap<Window, State>();
  const furnaceType = (type: string) => ['minecraft:furnace', 'minecraft:blast_furnace', 'minecraft:smoker'].some(t => type.startsWith(t));
  const enchantType = (type: string) => type.startsWith('minecraft:enchant');
  const anvilType = (type: string) => /^minecraft:(?:(?:chipped_|damaged_)?anvil)$/.test(type);
  const merchantType = (type: string) => type === 'minecraft:merchant';
  const request = (ctx: Context, type: string, fields: Record<string, unknown>) => ({ type, menuId: ctx.id, generation: ctx.generation, ...fields });
  async function command(ctx: Context, type: string, fields: Record<string, unknown>) { check(ctx); await send(request(ctx, type, fields)); check(ctx); }
  async function store(ctx: Context) { await storeCursor(ctx, ctx.window.inventoryStart, ctx.window.inventoryEnd); }
  async function clear(ctx: Context, slots: number[]) {
    await reserveCursor(ctx);
    for (const slot of slots) if (ctx.window.slots[slot]) {
      await recover(ctx, async () => { await pickup(ctx, slot); await store(ctx); }, () => slot);
    }
  }
  async function withCleanup<T>(ctx: Context, slots: number[], work: () => Promise<T>) {
    try { return await work(); }
    catch (error) {
      if ((error as Error).name === 'InventoryError' || isKnownActionError(error)) {
        try { check(ctx); await clear(ctx, slots); }
        catch (recoveryError) { (error as Error & { recoveryError?: unknown }).recoveryError = recoveryError; }
      }
      assertReady(); // An unknown recovery outcome must supersede the known failure.
      throw error;
    }
  }
  async function take(ctx: Context, slot: number) {
    const item = ctx.window.slots[slot];
    need(item, 'EmptySlot', `Nothing to take from slot ${slot}`);
    await recover(ctx, async () => {
      await reserveCursor(ctx, [slot]); await pickup(ctx, slot); await store(ctx);
    }, () => slot);
    return item;
  }
  function put(ctx: Context, slot: number, itemType: number | string, metadata: number | null, count: number, sourceStart = ctx.window.inventoryStart, sourceEnd = ctx.window.inventoryEnd) {
    return transfer(ctx, { itemType, metadata, count, sourceStart, sourceEnd, destStart: slot, destEnd: slot + 1 });
  }
  function checkedItem(ctx: Context, item: Item) {
    need(item && typeof item === 'object' && Number.isSafeInteger(item.count) && item.count > 0,
      'InvalidItem', 'Expected an observed Item');
    sourceSlot(ctx, item);
    return item;
  }
  async function putExact(ctx: Context, slot: number, item: Item) {
    let remaining = item.count;
    for (let source = ctx.window.inventoryStart; source < ctx.window.inventoryEnd && remaining; source++) {
      const candidate = ctx.window.slots[source];
      if (!sameStack(candidate, item)) continue;
      const count = Math.min(candidate!.count, remaining);
      await put(ctx, slot, item.type, item.metadata, count, source, source + 1); remaining -= count;
    }
    need(remaining === 0, 'InsufficientItems', 'The requested component-identical anvil item is no longer available');
  }
  function propertyArray(menu: Menu, length: number): menu is Menu & { properties: number[] } {
    return Array.isArray(menu.properties) && menu.properties.length >= length && menu.properties.slice(0, length).every(Number.isInteger);
  }
  function decoded(entry: StackObservation | Item | null, previous: Item | null | undefined): Item | null {
    const observed = entry as Item | null;
    if (!observed || !observed.count) return null;
    const value = observed.componentMap instanceof Map ? observed : decodeItem?.(entry as StackObservation);
    need(value && typeof value.type === 'number', 'MissingItemDecoder', 'Merchant items require the native Item decoder');
    return sameStack(previous, value) && previous!.count === value.count ? previous! : value;
  }
  function syncTrades(window: SpecializedWindow, menu: Menu, state: State) {
    const merchant = menu.merchant;
    if (!Array.isArray(merchant?.offers)) { window.trades = null; window.selectedTrade = null; state.ready = false; return; }
    const trades = window.trades ?? [];
    for (let index = 0; index < merchant.offers.length; index++) {
      const offer = merchant.offers[index], trade = trades[index];
      const first = decoded(offer.baseCostA, trade?.inputItem1), cost = decoded(offer.costA, trade?.costA);
      const second = decoded(offer.costB, trade?.inputItem2), output = decoded(offer.result, trade?.outputItem);
      need(first && cost && output, 'InvalidMerchantOffer', 'Native offer is missing an input or output');
      const updated = Object.assign(trade ?? {}, { inputItem1: first, inputItem2: second, outputItem: output, costA: cost,
        tradeDisabled: offer.outOfStock, nbTradeUses: offer.uses,
        maximumNbTradeUses: offer.maxUses, demand: offer.demand, specialPrice: offer.specialPrice,
        priceMultiplier: offer.priceMultiplier, xp: offer.xp, rewardExp: offer.rewardExp } satisfies Trade);
      trades[index] = updated;
    }
    trades.length = merchant.offers.length;
    window.trades = trades;
    window.selectedTrade = trades[merchant.selectedTrade] ?? null;
    if (!state.ready) { state.ready = true; emitWindow(window, 'ready'); }
  }
  function decorate(window: SpecializedWindow, state: State) {
    const queue = <T>(work: (ctx: Context) => Promise<T>) => queueWindow(window, work);
    // Any menu's buttons, as a player clicks them: a stonecutter's cut, a loom's pattern, a lectern's page.
    Object.assign(window, {
      buttons: [],
      clickButton: (index: number) => queue(async ctx => {
        need(Number.isInteger(index) && index >= 0, 'InvalidButton', 'clickButton takes a button index from 0');
        const choices = /^minecraft:(stonecutter|loom)$/.test(window.type);
        need(!choices || window.buttons.length, 'InvalidButton', window.type === 'minecraft:loom'
          ? 'This loom has no patterns until a banner and a dye are in' : 'This stonecutter has no cuts until its input is in');
        need(!window.buttons.length || index < window.buttons.length, 'InvalidButton',
          `This ${window.type.replace(/^minecraft:/, '')} has ${window.buttons.length} buttons now, 0 to ${window.buttons.length - 1}: see window.buttons`);
        await command(ctx, 'menu_button', { button: index });
      })
    } satisfies Pick<Window, 'buttons' | 'clickButton'>);
    if (furnaceType(window.type)) {
      Object.assign(window, {
        inputItem: () => window.slots[0], takeInput: () => queue(ctx => take(ctx, 0)),
        putInput: (type: number | string, metadata: number | null, count: number) => queue(ctx => put(ctx, 0, type, metadata, count)),
        fuelItem: () => window.slots[1], takeFuel: () => queue(ctx => take(ctx, 1)),
        putFuel: (type: number | string, metadata: number | null, count: number) => queue(ctx => put(ctx, 1, type, metadata, count)),
        outputItem: () => window.slots[2], takeOutput: () => queue(ctx => take(ctx, 2))
      } satisfies FurnaceMethods);
    } else if (enchantType(window.type)) {
      Object.assign(window, {
        enchantments: Array.from({ length: 3 }, () => ({ level: -1, expected: { enchant: -1, level: -1 } })),
        xpseed: -1,
        targetItem: () => window.slots[0],
        takeTargetItem: () => queue(ctx => take(ctx, 0)),
        putTargetItem: (item: Item) => queue(ctx => move(ctx, sourceSlot(ctx, item), 0)),
        putLapis: (item: Item) => queue(ctx => move(ctx, sourceSlot(ctx, item), 1)),
        enchant: (choice: number) => queue(async ctx => {
          choice = parseInt(String(choice), 10);
          need(state.ready, 'MissingEnchantmentOptions', 'Native enchantment options are not available');
          need(choice >= 0 && choice < 3 && window.enchantments![choice].level > 0,
            'InvalidEnchantment', 'Enchantment choice is unavailable');
          const before = window.slots[0];
          need(before, 'EmptySlot', 'Enchantment target is empty');
          await reserveCursor(ctx);
          await command(ctx, 'menu_button', { button: choice });
          const result = window.slots[0];
          need(result && (!sameStack(before, result) || before.count !== result.count),
            'NoProgress', 'Native enchantment action did not change the target item');
          return result;
        })
      } satisfies Omit<EnchantmentTable, keyof Window>);
    } else if (anvilType(window.type)) {
      const operate = (first: Item, second: Item | null, name?: string) => queue(async ctx => {
        need(name == null || typeof name === 'string', 'InvalidName', 'Anvil name must be a string');
        need((name?.length ?? 0) <= 35, 'InvalidName', 'Name is too long.');
        checkedItem(ctx, first); if (second) checkedItem(ctx, second);
        await withCleanup(ctx, [0, 1], async () => {
          await clear(ctx, [0, 1]);
          // Keep caller order: the anvil itself decides the result and its cost.
          await putExact(ctx, 0, first); if (second) await putExact(ctx, 1, second);
          await command(ctx, 'anvil_name', { name: name ?? '' });
          need(window.slots[2], 'AnvilResultUnavailable', 'The anvil makes nothing from these items and name: they don\'t combine, or it would cost 40 levels or more (Too Expensive!)');
          const cost = state.properties?.[0];
          need(cost == null || bot.game.gameMode === 'creative' || (bot.experience.level ?? 0) >= cost, 'NotEnoughLevels',
            `This costs ${cost} levels and you have ${bot.experience.level ?? 0}`);
          await take(ctx, 2);
          await clear(ctx, [0, 1]);
        });
      });
      Object.assign(window, {
        rename: (item: Item, name: string) => operate(item, null, name),
        combine: (first: Item, second: Item, name?: string) => {
          if (!second) return Promise.reject(Object.assign(new Error('combine requires two Items'), { name: 'InventoryError', code: 'InvalidItem' }));
          return operate(first, second, name);
        }
      } satisfies Omit<Anvil, keyof Window>);
    } else if (merchantType(window.type)) {
      Object.assign(window, {
        trades: null, selectedTrade: null,
        trade: (index: number, times?: number) => queue(ctx => trade(ctx, index, times))
      } satisfies Omit<Villager, keyof Window>);
    }
  }
  async function trade(ctx: Context, index: number, times?: number) {
    const window = ctx.window as SpecializedWindow;
    need(merchantType(window.type), 'NotMerchant', 'Expected a merchant window');
    index = parseInt(String(index), 10);
    const initial = window.trades?.[index];
    need(initial, 'InvalidTrade', 'Trade index is unavailable');
    const remaining = initial.maximumNbTradeUses - initial.nbTradeUses;
    times = times || remaining;
    need(Number.isSafeInteger(times) && times > 0 && times <= remaining && times <= 256 && !initial.tradeDisabled,
      'InvalidTradeCount', 'Trade count must be positive, available and at most 256');
    let completedTrades = 0;
    try {
      await withCleanup(ctx, [0, 1], async () => {
        await reserveCursor(ctx);
        for (let operation = 0; operation < times; operation++) {
          const offer = window.trades?.[index];
          need(offer && !offer.tradeDisabled && offer.nbTradeUses < offer.maximumNbTradeUses,
            'TradeUnavailable', 'Native trade is exhausted or unavailable');
          // MerchantMenu.tryMoveItems uses ItemCost.test (component predicates),
          // fills actual payments and preserves items. Repeat to refill safely;
          // never approximate those predicates from a representative cost Item.
          await command(ctx, 'select_trade', { index });
          const selected = window.trades?.[index];
          // Native autofill can give all of a shared payment item to A, starving
          // B. Split only A's surplus; the resulting native output still decides
          // whether B's component predicate accepts it.
          const missingSecond = selected?.inputItem2 ? selected.inputItem2.count - (window.slots[1]?.count ?? 0) : 0;
          if (!window.slots[2] && missingSecond > 0 && window.slots[0]?.type === selected!.inputItem2!.type &&
            window.slots[0].count >= selected!.costA.count + missingSecond) {
            await put(ctx, 1, selected!.inputItem2!.type, selected!.inputItem2!.metadata, missingSecond, 0, 1);
          }
          const output = window.slots[2];
          need(selected && window.selectedTrade === selected && output && sameStack(output, selected.outputItem) && output.count === selected.outputItem.count,
            'TradeResultUnavailable', 'Native trade has no matching payable result');
          const uses = selected.nbTradeUses;
          await pickup(ctx, 2);
          need(window.trades?.[index]?.nbTradeUses === uses + 1, 'UnexpectedTradeResult', 'Native pickup did not confirm exactly one trade');
          completedTrades++;
          await store(ctx);
        }
        await clear(ctx, [0, 1]);
      });
    } catch (error) { (error as Error & { completedTrades?: number }).completedTrades = completedTrades; throw error; }
  }
  // decorate() and syncWindow() give each window its workstation members.
  function open<T extends Window>(block: Block, matches: (type: string) => boolean, name: string): Promise<T> {
    return bot.openBlock(block).then(window => {
      need(matches(window.type), 'UnexpectedWindow', `Expected ${name}, got ${window.type}`);
      return window as T;
    });
  }
  const openFurnace: Bot['openFurnace'] = block => open<Furnace>(block, furnaceType, 'a furnace-like window').then(window => {
    need(windows.get(window)!.properties, 'MissingFurnaceProperties', 'Native furnace properties are unavailable');
    return window;
  });
  const openAnvil: Bot['openAnvil'] = block => open<Anvil>(block, anvilType, 'an anvil');
  const openEnchantmentTable: Bot['openEnchantmentTable'] = block => {
    try { need(block?.name === 'enchanting_table', 'InvalidBlock', 'Expected enchanting_table'); }
    catch (error) { return Promise.reject(error); }
    return open<EnchantmentTable>(block, enchantType, 'an enchantment table');
  };
  const openVillager: Bot['openVillager'] = entity => {
    try { need(entity?.name === 'villager', 'InvalidEntity', 'Expected a villager entity'); }
    catch (error) { return Promise.reject(error); }
    return bot.openEntity(entity).then(window => {
      need(merchantType(window.type), 'UnexpectedWindow', 'Expected a merchant window');
      need((window as SpecializedWindow).trades !== null, 'MissingMerchantOffers', 'Native merchant offers are unavailable');
      return window as Villager;
    });
  };
  const methods = { openFurnace, openAnvil, openEnchantmentTable, openVillager } satisfies Pick<Bot, 'openFurnace' | 'openAnvil' | 'openEnchantmentTable' | 'openVillager'>;
  Object.assign(bot, methods);
  return { methods, syncWindow(window: SpecializedWindow, menu: Menu) {
    let state = windows.get(window);
    if (!state) { state = { ready: false }; windows.set(window, state); decorate(window, state); }
    if (Array.isArray(menu.buttons)) window.buttons = menu.buttons;
    if (furnaceType(window.type)) {
      if (!propertyArray(menu, 4)) return;
      const values = menu.properties.slice(0, 4);
      const [fuel, totalFuel, progress, totalProgress] = values;
      Object.assign(window, { fuel: totalFuel ? fuel / totalFuel : 0,
        fuelSeconds: totalFuel ? fuel * .05 : 0, totalProgress,
        progress: totalProgress ? progress / totalProgress : 0, progressSeconds: totalProgress ? (totalProgress - progress) * .05 : 0 } satisfies FurnaceMetrics);
      state.properties = values;
    } else if (enchantType(window.type)) {
      const valid = propertyArray(menu, 10);
      const values = valid ? menu.properties : new Array(10).fill(-1);
      for (let index = 0; index < 3; index++) Object.assign(window.enchantments![index], {
        level: values[index], expected: { enchant: values[index + 4], level: values[index + 7] } });
      window.xpseed = values[3];
      state.ready = valid && window.enchantments!.every(option => option.level >= 0);
      // ready is each time offers appear for the item put in, which happens after the table is open.
      const offered = state.ready && window.enchantments!.some(option => option.level > 0);
      if (offered && !state.offered) emitWindow(window, 'ready');
      state.offered = offered;
    } else if (anvilType(window.type)) {
      // The level cost of what's in the anvil.
      if (propertyArray(menu, 1)) state.properties = menu.properties.slice(0, 1);
    } else if (merchantType(window.type)) syncTrades(window, menu, state);
  } };
}
