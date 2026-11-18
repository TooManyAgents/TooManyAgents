import type { Vec3 } from 'vec3';
import type { Block as PublicBlock } from './api/index.js';
import type { VersionData } from './registry-data.mjs';

// NBT and chat components contain upstream-defined dynamic values.
type Dynamic = any;
type RegistryBlock = VersionData['blocksArray'][number] & {
  shapes?: number[][]; stateShapes?: number[][][];
};
type BlockRegistry = Pick<VersionData, 'blocksArray' | 'blockCollisionShapes' | 'materials' | 'language'> & {
  effectsByName: Record<string, { id: number }>;
  enchantmentsByName: Record<string, { name: string }>;
  biomes?: Record<number, { name: string }>;
};
export type RawBlock = InstanceType<ReturnType<typeof createBlockClass>['Block']>;
export type ValidBlock = RawBlock & { type: number; stateId: number; hardness: number; material: string; drops: unknown[] };


// Registry data is bundled at build time. Required fields: blocksArray,
// blockCollisionShapes, materials, effectsByName,
// enchantmentsByName, language (minecraft-data 3.117.0, PC 1.21.1).
// Constructors preserve upstream defaults, not observed world values. The
// caller supplies position (the bundled Vec3), light, skyLight and typed entity
// NBT from snapshots, and passes the observed biome ID to the constructor.
// setSignText only mutates this object's NBT; it does not edit the world.
export function createBlockClass (registry: BlockRegistry) {
  for (const field of ['blocksArray', 'blockCollisionShapes', 'materials', 'effectsByName', 'enchantmentsByName', 'language'] as const) {
    if (registry[field] == null) throw new Error(`Block registry is missing ${field}`)
  }
  const blocks = Object.fromEntries(registry.blocksArray.map(block => [block.id, block]))
  const blocksByStateId: RegistryBlock[] = []
  for (const block of registry.blocksArray) {
    for (let id = block.minStateId; id <= block.maxStateId; id++) blocksByStateId[id] = block
  }
  function Biome (id: number) {
    // Correct the pinned Block loader's version-object/registry mix-up.
    // Production supplies metadata indexed by the actual native biome IDs.
    return registry.biomes?.[id] ?? { color: 0, height: null, name: '', rainfall: 0, temperature: 0, id }
  }
  const sign = signMethods(registry.language)
  const shapes = registry.blockCollisionShapes
  for (const block of registry.blocksArray as RegistryBlock[]) {
    const shapesId = shapes.blocks[block.name]
    block.shapes = shapes.shapes[Array.isArray(shapesId) ? shapesId[0] : shapesId]
    if (block.states && Array.isArray(shapesId)) block.stateShapes = shapesId.map(id => shapes.shapes[id])
  }

  function getEffectLevel (effectName: string, effects: Record<number, { amplifier: number }>) {
    const effectDescriptor = registry.effectsByName[effectName]
    if (!effectDescriptor) {
      return 0
    }
    const effectInfo = effects[effectDescriptor.id]
    if (!effectInfo) {
      return 0
    }
    return effectInfo.amplifier + 1
  }

  function getEnchantmentLevel (enchantmentName: string, enchantments: { name?: unknown; lvl: number }[]) {
    const enchantmentDescriptor = registry.enchantmentsByName[enchantmentName]
    if (!enchantmentDescriptor) {
      return 0
    }

    for (const enchInfo of enchantments) {
      if (typeof enchInfo.name === 'string') {
        if (enchInfo.name.includes(enchantmentName)) {
          return enchInfo.lvl
        }
      } else if (enchInfo.name === enchantmentDescriptor.name) {
        return enchInfo.lvl
      }
    }
    return 0
  }

  function getMiningFatigueMultiplier (effectLevel: number) {
    switch (effectLevel) {
      case 0: return 1.0
      case 1: return 0.3
      case 2: return 0.09
      case 3: return 0.0027
      default: return 8.1E-4
    }
  }

  class Block {
    #metadata: number; #properties: Record<string, string | number | boolean>; #harvestTools: Record<number, boolean> | undefined;
    declare type: number | undefined;
    declare light: number;
    declare skyLight: number;
    declare biome: { name: string };
    declare position: Vec3 | null;
    declare stateId: number | null | undefined;
    declare name: string;
    declare hardness: number | null;
    declare displayName: string;
    declare shapes: number[][];
    declare boundingBox: 'block' | 'empty';
    declare transparent: boolean;
    declare diggable: boolean;
    declare material?: string;
    declare drops?: unknown[];
    declare isWaterlogged: boolean | undefined;
    declare entity?: Dynamic;
    constructor (type: number | undefined, biomeId: number, metadata: number, stateId?: number) {
      this.type = type
      this.#metadata = metadata ?? 0
      this.light = 0
      this.skyLight = 0
      this.biome = Biome(biomeId)
      this.position = null
      this.stateId = stateId

      if (stateId === undefined && type !== undefined) {
        const b = blocks[type]
        // Make sure the block is actually valid and metadata is within valid bounds
        this.stateId = b === undefined ? null : Math.min(b.minStateId + metadata, b.maxStateId)
      }

      const blockEnum = blocksByStateId[this.stateId as number]
      if (blockEnum) {
        this.#metadata = (this.stateId as number) - blockEnum.minStateId
        this.type = blockEnum.id
        this.name = blockEnum.name
        this.hardness = blockEnum.hardness
        this.displayName = blockEnum.displayName
        this.shapes = blockEnum.shapes!
        if (blockEnum.stateShapes) {
          if (blockEnum.stateShapes[this.#metadata] !== undefined) {
            this.shapes = blockEnum.stateShapes[this.#metadata]
          } else {
            // Default to shape 0
            this.shapes = blockEnum.stateShapes[0]
          }
        } else if (blockEnum.variations) {
          const variations = blockEnum.variations
          for (const i in variations) {
            if (variations[i].metadata === metadata) {
              this.displayName = variations[i].displayName
              this.shapes = (variations[i] as typeof variations[number] & { shapes: number[][] }).shapes
            }
          }
        }
        this.boundingBox = blockEnum.boundingBox
        this.transparent = blockEnum.transparent
        this.diggable = blockEnum.diggable
        this.material = blockEnum.material
        this.#harvestTools = blockEnum.harvestTools
        this.drops = blockEnum.drops
      } else {
        this.name = ''
        this.displayName = ''
        this.shapes = []
        this.hardness = 0
        this.boundingBox = 'empty'
        this.transparent = true
        this.diggable = false
      }

      this.#properties = {}
      if (blockEnum && blockEnum.states) {
        let data = this.#metadata
        for (let i = blockEnum.states.length - 1; i >= 0; i--) {
          const prop = blockEnum.states[i]
          this.#properties[prop.name] = propValue(prop, data % prop.num_values)
          data = Math.floor(data / prop.num_values)
        }
      }
      this.isWaterlogged = this.#properties.waterlogged as boolean | undefined

      // Extras - Inject helper methods based on the specific block type.
      if (this.name.includes('sign')) {
        Object.defineProperties(this, Object.getOwnPropertyDescriptors(sign))
      }
    }

    static fromStateId (stateId: number, biomeId: number) {
      return new Block(undefined, biomeId, 0, stateId)
    }

    get blockEntity () {
      return this.entity ? simplifyNbt(this.entity) : undefined
    }

    getProperties () {
      return { ...this.#properties }
    }

    canHarvest (heldItemType: number | null) {
      if (!this.#harvestTools) { return true }; // for blocks harvestable by hand
      return heldItemType && this.#harvestTools && this.#harvestTools[heldItemType]
    }
  }

  function propValue (state: NonNullable<RegistryBlock['states']>[number], value: number) {
    if (state.type === 'bool') return !value
    // Ints list their values as text, and some don't start at 0 (a leaf's distance is 1 to 7).
    if (state.type === 'int') return state.values ? Number(state.values[value]) : value
    return state.values ? state.values[value] as string : value
  }
  function digTime (block: Pick<PublicBlock, 'material' | 'hardness' | 'canHarvest'>, heldItemType: number | null, creative: boolean, inWater: boolean, notOnGround: boolean, enchantments: { name?: unknown; lvl: number }[] = [], effects: Record<number, { amplifier: number }> = {}) {
      if (creative) return 0

      // minecraft-data files a block that needs a better pickaxe (ores, metal blocks, obsidian) under the tier that can't
      // mine it, with only that tier's tools as multipliers. Every such block is a pickaxe's.
      const material = String(block.material).startsWith('incorrect_for_') ? 'mineable/pickaxe' : block.material as string
      const materialToolMultipliers = registry.materials[material]
      const isBestTool = heldItemType && materialToolMultipliers && materialToolMultipliers[heldItemType]

      // Compute breaking speed multiplier
      let blockBreakingSpeed = 1

      if (isBestTool) {
        blockBreakingSpeed = materialToolMultipliers[heldItemType]
      }

      // Efficiency is applied if tools speed multiplier is more than 1.0
      const efficiencyLevel = getEnchantmentLevel('efficiency', enchantments)
      if (efficiencyLevel > 0 && blockBreakingSpeed > 1.0) {
        blockBreakingSpeed += efficiencyLevel * efficiencyLevel + 1
      }

      // Haste is always considered when effect is present, and when both
      // Conduit Power and Haste are present, highest level is considered
      const hasteLevel = Math.max(
        getEffectLevel('Haste', effects),
        getEffectLevel('ConduitPower', effects))

      if (hasteLevel > 0) {
        blockBreakingSpeed *= 1 + (0.2 * hasteLevel)
      }

      // Mining fatigue is applied afterwards, but multiplier only decreases up to level 4
      const miningFatigueLevel = getEffectLevel('MiningFatigue', effects)

      if (miningFatigueLevel > 0) {
        blockBreakingSpeed *= getMiningFatigueMultiplier(miningFatigueLevel)
      }

      // Apply 5x breaking speed de-buff if we are submerged in water and do not have aqua affinity
      const aquaAffinityLevel = getEnchantmentLevel('aqua_affinity', enchantments)

      if (inWater && aquaAffinityLevel === 0) {
        blockBreakingSpeed /= 5.0
      }

      // We always get 5x breaking speed de-buff if we are not on the ground
      if (notOnGround) {
        blockBreakingSpeed /= 5.0
      }

      // Compute block breaking delta (breaking progress applied in a single tick)
      const blockHardness = block.hardness
      const matchingToolMultiplier = block.canHarvest(heldItemType) ? 30.0 : 100.0

      let blockBreakingDelta = blockBreakingSpeed / blockHardness / matchingToolMultiplier

      // Delta will always be zero if block has -1.0 durability
      if (blockHardness === -1.0) {
        blockBreakingDelta = 0.0
      }

      // We will never be capable of breaking block if delta is zero, so abort now and return infinity
      if (blockBreakingDelta === 0.0) {
        return Infinity
      }

      // If breaking delta is more than 1.0 per tick, the block is broken instantly, so return 0
      if (blockBreakingDelta >= 1.0) {
        return 0
      }

      // Determine how many ticks breaking will take, then convert to millis and return result
      // We round ticks up because if progress is below 1.0, it will be finished next tick

      const ticksToBreakBlock = Math.ceil(1.0 / blockBreakingDelta)
      return ticksToBreakBlock * 50
    }
  return { Block, digTime };
}

// The typed object representation is identical to prismarine-nbt's builders.
const nbt = {
  comp: (value: Dynamic, name = '') => ({ type: 'compound', name, value }),
  string: (value: Dynamic) => ({ type: 'string', value }),
  byte: (value: Dynamic) => ({ type: 'byte', value }),
  list: (value: Dynamic) => ({ type: 'list', value: { type: value?.type ?? 'end', value: value?.value ?? [] } })
}

function simplifyNbt (data: Dynamic): Dynamic {
  function transform (value: Dynamic, type: string): Dynamic {
    if (type === 'compound') {
      return Object.keys(value).reduce((acc: Dynamic, key: string) => {
        acc[key] = simplifyNbt(value[key])
        return acc
      }, {})
    }
    if (type === 'list') return value.value.map((v: Dynamic) => transform(v, value.type))
    return value
  }
  return transform(data.value, data.type)
}

function signMethods (language: Record<string, string>) {
  function toJsonArray (text: Dynamic) {
    if (typeof text === 'string') return text.split('\n').map(line => JSON.stringify({ text: line }))
    if (Array.isArray(text)) {
      return text.map((t: Dynamic) => t?.toJSON
        ? JSON.stringify(t.toJSON())
        : typeof t === 'object' ? JSON.stringify(t) : JSON.stringify({ text: t }))
    }
    return []
  }

  function deepMerge (target: Dynamic, source: Dynamic) {
    for (const [key, value] of Object.entries(source)) {
      if (!(key in target)) target[key] = value
      else if (typeof value === 'object' && !Array.isArray(value)) deepMerge(target[key], value)
    }
  }

  function setText (block: Dynamic, side: string, text: Dynamic) {
    const messages = toJsonArray(text)
    if (!block.entity) block.entity = nbt.comp({ id: nbt.string('minecraft:sign') })
    // Keep the upstream spelling and one-message default, including isWaxed.
    deepMerge(block.entity, nbt.comp({
      isWaxed: nbt.byte(0),
      back_text: nbt.comp({
        has_glowing_text: nbt.byte(0), color: nbt.string('black'),
        messages: nbt.list(nbt.string(['{"text":""}']))
      }),
      front_text: nbt.comp({
        has_glowing_text: nbt.byte(0), color: nbt.string('black'),
        messages: nbt.list(nbt.string(['{"text":""}']))
      })
    }))
    block.entity.value[side].value.messages.value.value = messages
  }

  function getText (block: Dynamic, side: string) {
    if (!block.entity) return ''
    const messages = block.entity?.value?.[side]?.value?.messages?.value?.value
    if (!messages) return ''
    return messages.map((text: string) => {
      const parsed = JSON.parse(text)
      return typeof parsed === 'string' ? parsed : new SignChatMessage(parsed).toString(language)
    }).join('\n')
  }

  return {
    setSignText (front: Dynamic, back?: Dynamic) {
      if (front !== undefined) setText(this, 'front_text', front)
      if (back !== undefined) setText(this, 'back_text', back)
    },
    getSignText () { return [getText(this, 'front_text'), getText(this, 'back_text')] },
    get signText () { return this.getSignText()[0] },
    set signText (text: Dynamic) { this.setSignText(text) }
  }
}

// Only ChatMessage parsing and plain-text rendering are needed by Block.
// Preserve upstream component precedence, validation, translation formatting,
// and depth/length limits; no ChatMessage object is exposed by this module.
class SignChatMessage {
  declare text?: string | number; declare translate?: string; declare fallback?: string; declare with?: SignChatMessage[];
  declare selector?: string; declare keybind?: string; declare score?: Dynamic; declare extra?: SignChatMessage[];
  constructor (message: Dynamic) {
    let json
    if (typeof message === 'string') json = message === '' ? { text: '' } : formattedString(message)
    else if (typeof message === 'number') json = { text: message }
    else if (Array.isArray(message)) json = { extra: message }
    else if (typeof message === 'object') json = sanitizeChat(message)
    else throw new Error('Expected String or Object for Message argument')

    if (typeof json.text === 'string' || typeof json.text === 'number') this.text = json.text
    else if (typeof json[''] === 'string' || typeof json[''] === 'number') this.text = json['']
    else if (typeof json.translate === 'string') {
      this.translate = json.translate
      if (typeof json.fallback === 'string') this.fallback = json.fallback
      if (typeof json.with === 'object') {
        if (!Array.isArray(json.with)) throw new Error('Expected with property to be an Array in ChatMessage')
        this.with = json.with.map((entry: Dynamic) => new SignChatMessage(entry))
      }
    } else if (typeof json.selector === 'string') this.selector = json.selector
    else if (typeof json.keybind === 'string') this.keybind = json.keybind
    else if (typeof json.score === 'object' && json.score !== null) this.score = json.score

    if (typeof json.extra === 'object') {
      if (!Array.isArray(json.extra)) throw new Error('Expected extra property to be an Array in ChatMessage')
      this.extra = json.extra.map((entry: Dynamic) => new SignChatMessage(entry))
    }
    // Upstream validates events even though plain text does not display them.
    if (json.color && !chatColors.includes(json.color)) json.color.match(/#[a-fA-F\d]{6}/)
    if (typeof json.clickEvent === 'object' && typeof json.clickEvent.action !== 'string') {
      throw new Error('ClickEvent action missing in ChatMessage')
    }
    if (typeof json.hoverEvent === 'object' && typeof json.hoverEvent.action !== 'string') {
      throw new Error('HoverEvent action missing in ChatMessage')
    }
  }

  toString (lang: Record<string, string>, depth = 0) {
    if (depth > 8) return ''
    let message = ''
    if (typeof this.text === 'string' || typeof this.text === 'number') message += this.text
    else if (this.translate !== undefined) {
      const args = (this.with ?? []).map(entry => entry.toString(lang, depth + 1))
      let format = Object.hasOwn(lang, this.translate) ? lang[this.translate] : null
      if (format === null && this.fallback !== undefined) format = this.fallback
      if (format === null) format = this.translate
      let i = 0
      message += format.replace(/%(?:(\d+)\$)?(s|%)/g, (match, index) => {
        if (match === '%%') return '%'
        const argument = index ? parseInt(index) - 1 : i++
        return args[argument] !== undefined ? args[argument] : ''
      })
    } else if (this.selector !== undefined) message += this.selector
    else if (this.keybind !== undefined) message += this.keybind
    else if (this.score !== undefined && this.score.name && this.score.objective) {
      message += `<score:${this.score.name}:${this.score.objective}>`
    }
    if (this.extra) message += this.extra.map(entry => entry.toString(lang, depth + 1)).join('')
    return message.replace(/§[0-9a-flnmokr]/g, '').replace(/\0/g, '').slice(0, 4096)
  }
}

const chatColors = [
  'black', 'dark_blue', 'dark_green', 'dark_aqua', 'dark_red', 'dark_purple',
  'gold', 'gray', 'dark_gray', 'blue', 'green', 'aqua', 'red', 'light_purple',
  'yellow', 'white', 'obfuscated', 'bold', 'strikethrough', 'underlined', 'italic', 'reset'
]

function sanitizeChat (obj: Dynamic): Dynamic {
  if (Array.isArray(obj)) return obj.map(sanitizeChat)
  if (obj && typeof obj === 'object') {
    const result: Dynamic = {}
    for (const [key, value] of Object.entries(obj)) {
      if (key === '' && typeof value !== 'string' && typeof value !== 'number') continue
      if (typeof value === 'number' && key === '') {
        result.text = Math.round(value * 1000) / 1000
        continue
      }
      result[key] = sanitizeChat(value)
    }
    return result
  }
  return obj
}

// MessageBuilder.fromString's component nesting matters for the depth limit.
// Styles themselves are discarded because this path only returns plain text.
function formattedString (str: string) {
  let last: Dynamic = null
  let current = ''
  for (let i = str.length - 1; i > -1; i--) {
    const char = str.substring(i, i + 1)
    if (char !== '§') current += char
    else {
      const text = current.split('').reverse()
      text.shift()
      const next: Dynamic = { text: text.join('') }
      if (last !== null) next.extra = [last]
      last = next
      current = ''
    }
  }
  if (current !== '') {
    const next: Dynamic = { text: current.split('').reverse().join('') }
    if (last !== null) next.extra = [last]
    last = next
  }
  return last
}
