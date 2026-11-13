import type { Bot, PackResult } from './api/index.js';
import type { ServerRecipe } from './recipes.js';
import { noLook } from './guard.js';

type Request = <T>(operation: string, value: unknown) => Promise<T>;

// The plugin reads and writes the pack folders; the game checks who may change it, installs the pack and reloads.
export function installPacks(request: Request, setRecipes: (recipes: ServerRecipe[]) => void) {
  // A reload can change the game's recipes, so craft and recipesFor see the new ones once this resolves.
  async function changed(result: PackResult) {
    if (!result.applied) return result;
    try { setRecipes((await request<{ recipes: ServerRecipe[] }>('recipes', {})).recipes); }
    catch (error) { throw new Error(`Pack ${result.name} was applied, but this script couldn't read the new recipes: ${(error as Error).message}`); }
    return result;
  }
  const requireString = (value: unknown, what: string) => {
    if (typeof value !== 'string' || !value) throw new TypeError(`Expected ${what}`);
  };
  const pack: Bot['pack'] = {
    async apply(folder, name) {
      noLook('use packs');
      requireString(folder, 'a folder in your working folder');
      if (name !== undefined) requireString(name, 'a pack name');
      return changed(await request<PackResult>('pack', { action: 'apply', folder, name }));
    },
    async list() {
      noLook('use packs');
      return (await request<{ packs: Awaited<ReturnType<Bot['pack']['list']>> }>('pack', { action: 'list' })).packs;
    },
    async pull(name, folder) {
      noLook('use packs');
      requireString(name, 'a pack name');
      if (folder !== undefined) requireString(folder, 'a folder in your working folder');
      return (await request<{ paths: string[] }>('pack', { action: 'pull', name, folder })).paths;
    },
    async enable(name) {
      noLook('use packs');
      requireString(name, 'a pack name');
      return changed(await request<PackResult>('pack', { action: 'enable', name }));
    },
    async disable(name) {
      noLook('use packs');
      requireString(name, 'a pack name');
      return changed(await request<PackResult>('pack', { action: 'disable', name }));
    },
  };
  // Assets and resource packs are the agent's own player's game's; reading assets is fine in a look.
  const assets: Bot['assets'] = {
    async list(pattern) {
      requireString(pattern, 'an asset pattern like minecraft:textures/block/*_ore.png');
      return request<string[]>('assets', { action: 'list', pattern });
    },
    async save(pattern, folder) {
      requireString(pattern, 'an asset pattern like minecraft:textures/block/*_ore.png');
      requireString(folder, 'a folder in your working folder');
      return request<string[]>('assets', { action: 'save', pattern, folder });
    },
  };
  type Changed = { name: string; enabled: boolean };
  const resourcePack: Bot['resourcePack'] = {
    async apply(folder, name) {
      noLook('use resource packs');
      requireString(folder, 'a folder in your working folder');
      if (name !== undefined) requireString(name, 'a pack name');
      return request<Changed>('resourcePack', { action: 'apply', folder, name });
    },
    async list() {
      noLook('use resource packs');
      return request<Awaited<ReturnType<Bot['resourcePack']['list']>>>('resourcePack', { action: 'list' });
    },
    async enable(name) {
      noLook('use resource packs');
      requireString(name, 'a pack name');
      return request<Changed>('resourcePack', { action: 'enable', name });
    },
    async disable(name) {
      noLook('use resource packs');
      requireString(name, 'a pack name');
      return request<Changed>('resourcePack', { action: 'disable', name });
    },
  };
  return { pack, assets, resourcePack } satisfies Pick<Bot, 'pack' | 'assets' | 'resourcePack'>;
}
