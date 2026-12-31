# Scripting API conformance

Deterministic cases that exercise every public scripting API member and every physical tool option against a live
test client, without a model turn per call, so the same cases can be run on each Minecraft target and compared.

A case runs as the `Conformance` agent's real tool call: in a development game, `tools/game tool` (and this runner)
reach the plugin's own registered tool handler through `dev.tool` (`bb-plugin/game-api.ts`), exactly as a model's
call would. `tools/game tool --raw` still reaches Java's raw script operations.

## Running

A run is slow. Run the areas or cases a change to the scripting API or the agent tools touches, and every area only
when the user asks. It is not a check for changes elsewhere.

```sh
tools/dev start conf1 --target 1.21.1          # outside the sandbox; once
tools/conformance/run --client conf1           # every area
tools/conformance/run --client conf1 blocks    # one area
tools/conformance/run --client conf1 'blocks/dig breaks a block and reports the update' -v   # one case, with its facts
tools/conformance/run --coverage 1.21.1        # coverage of the saved results, every uncovered id listed
tools/conformance/run --compare 1.21.1 26.3    # the same cases on two targets
CONFORMANCE_GUEST=conf2 tools/conformance/run --client conf1 multiplayer multiplayer_server   # with a second client on the same target as guest
```

The first run spawns the `Conformance` agent with one short model turn, since a tool call needs its BB thread. After
that no run spends a model turn; a case that wakes the agent fails and stops the run.

Results go to `run/conformance/<target>/<area>.json`: per case its status, facts, oracle results, claimed and touched
ids. A full run fails while any id is uncovered. Members found on `bot`, an entity, a window, a block or an item at
runtime that the declarations don't list are in `_undeclared.json` and printed.

Ids come from `api.mjs`, which reads the declarations in `bb-plugin/scripting/api/*.ts` with the same walk that
generates the tma-scripting skill, and the tools and options in `bb-plugin/surface/tools.json`:
`bot.blockAt`, `Block.name`, `bot.settings.mainHand`, `bot.players[].username`, `bot.event:blockUpdate`,
`Window.event:updateSlot`, `bot.chat(text, options)` for an overload, `Vec3`, `fs`, `tool:minecraft_run.background`.

## Writing a case

An area is one file in `cases/`, with its own arena: `NAME.js` for script cases, `NAME.py` for tool cases.

```js
area({ origin: [200, -60, 0], mode: 'creative_commands', setup: ['fill ~-6 ~ ~-6 ~6 ~4 ~6 minecraft:air'] });

test('blockAt reads a block and its state', ['bot.blockAt', 'Block.name', 'Block.position', 'Block.getProperties'],
  { setup: ['setblock ~2 ~ ~ minecraft:oak_stairs[facing=east,half=top]'] }, async t => {
    const stairs = bot.blockAt(at(2, 0, 0));
    const { facing } = stairs.getProperties();
    t.oracle(`execute if block ${xyz(stairs.position)} minecraft:${stairs.name}[facing=${facing}]`);
    return { name: stairs.name, position: rel(stairs.position), facing };
  });
```

- `test(name, covers, [options,] async t => facts)`. Each case runs as its own script, after its `setup` commands.
  Return facts; throw (or let the API throw) to fail. A case that expects an error catches it and returns its `code`.
- Commands in `setup` and oracles run as the player at the area's origin, so `~` is relative to it. `{agent}` is the
  agent's UUID. The agent stands at the origin when the area starts, in the area's `mode`. A `setup` step can also be
  one of the player's own inputs, as `tools/game ui` sends it: `{ ui: 'dev_press', button: 0, ticks: 100 }`.
- Helpers: `at(dx, dy, dz)` a position from the origin, `rel(position)` back to `[dx, dy, dz]`, `xyz(position)` for
  a command, `nextEvent(name, { ms, where, emitter })` the next event's listener arguments.
- `covers` lists the ids the case exercises. The runner fails a claim the case never touched: `bot`, `fs` and the
  other globals are recording proxies, so a claim counts only if the case read or called that member, or a listener
  of its received that event. Members used inside callbacks other than listeners (a `findBlocks` matcher) aren't seen.
- Python cases (`cases/tools.py`) list `CASES = [(name, covers, [options,] function)]` and `AREA`; the function gets
  `t.call(tool, arguments) -> (body, isError)`, `t.command`, `t.oracle` and `t.agent()` (the game's record of the
  agent), and fails with `assert`. They claim `tool:` ids, and the API ids a script they ran used once its result shows
  they happened: `t.exercised('bot.event:death')`.

### Facts must be stable

Facts are compared across targets, so they are values both versions should agree on: names, counts, booleans, error
codes, positions relative to the origin and rounded to blocks. Never ids, UUIDs, ticks, times, exact coordinates after
movement, velocities, registry sizes, display names or translated text, or whole registry or tab-completion dumps:
take a fixed sample (`registry.blocksByName.stone.name`). Sort anything whose order isn't defined. A real version
difference goes in `differences.json` (`{"case": "area/name", "fact": "key", "reason": "..."}`); keep it tiny. A case
for something only one version has (26.3's copper chests) is defined behind `bot.version` and listed there without a fact.

### Check against an oracle

A fact the API reports should be checked against the game itself, never against the API: `t.oracle(command, expect)`
runs a command after the case. `true`/`false` expects it to succeed or fail (`execute if block`, `execute if entity`),
a number is its result (`execute if items block ~ ~ ~ container.* minecraft:apple` counts them, `data get entity
{agent} Health`). Build the command from what the API said, so a wrong answer fails.

### Fixtures that work on both versions

Command and NBT syntax changed between 1.21.1 and 26.3. Use plain commands (`setblock`, `fill`, `item replace`,
`summon` with no NBT then `item replace entity`) and block states, which both read alike. For anything with block
entity data (signs, lecterns, filled containers, banners), build it once on a 1.21.1 client and save it:

```sh
tools/conformance/run --client conf1 --save-structure containers_barrel 200 -60 1012 201 -60 1012
```

That writes `structures/containers_barrel.nbt` (vanilla structure format, block entities included; name it after your
area). Every run installs `structures/` into the world, and `place template conformance:containers_barrel ~ ~ ~`
places it on either version.

### Keep it fast and quiet

- Areas run in their own arenas (`origin`), 200 blocks apart, so nothing of one is in view of another.
- Each case is one script run (about half a second), so leave state as the next case expects or set it in `setup`.
- Don't let three actions fail in a row with no call waiting, and don't leave a background script unread: either wakes
  the agent for a model turn. `death` ends the script, so a case where the agent dies can't return facts.
- An idle script starts only once the body is free, and the game keeps a body that a turn's script used for that turn
  until it sees the turn end: through this runner that takes most of a minute.
