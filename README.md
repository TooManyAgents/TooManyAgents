> [!WARNING]
> Super alpha, expect hella breaking changes and general confusion

Too Many Agents is a minecraft mod that turns your coding agents into mobs
in a minecraft world. World agents have full access to minecraft and can play the game with you.
Its also a full agentic development environment complete with in-game browser screens and simple
but flexible tools for setting up your own virtual workspaces or software factories.

Too Many Agents is built on top of [bb](https://github.com/get-bb/bb). The following harnesses are supported out of the box:

<img src="docs/providers/claude.png" width="18" alt="Claude Code" title="Claude Code">&emsp;&emsp;
<picture><source media="(prefers-color-scheme: light)" srcset="docs/providers/openai-light.png"><img src="docs/providers/openai.png" width="18" alt="Codex" title="Codex"></picture>&emsp;&emsp;
<picture><source media="(prefers-color-scheme: light)" srcset="docs/providers/cursor-light.png"><img src="docs/providers/cursor.png" width="18" alt="Cursor" title="Cursor"></picture>&emsp;&emsp;
<picture><source media="(prefers-color-scheme: light)" srcset="docs/providers/opencode-light.png"><img src="docs/providers/opencode.png" width="18" alt="OpenCode" title="OpenCode"></picture>&emsp;&emsp;
<img src="docs/providers/pi.png" width="18" alt="Pi" title="Pi">&emsp;&emsp;
<img src="docs/providers/omp.png" width="18" alt="Oh My Pi" title="Oh My Pi">&emsp;&emsp;
<picture><source media="(prefers-color-scheme: light)" srcset="docs/providers/grok-light.png"><img src="docs/providers/grok.png" width="18" alt="Grok" title="Grok"></picture>&emsp;&emsp;
<picture><source media="(prefers-color-scheme: light)" srcset="docs/providers/hermes-light.png"><img src="docs/providers/hermes.png" width="18" alt="Hermes Agent" title="Hermes Agent"></picture>&emsp;&emsp;
<picture><source media="(prefers-color-scheme: light)" srcset="docs/providers/amp-light.png"><img src="docs/providers/amp.png" width="18" alt="Amp" title="Amp"></picture>&emsp;&emsp;
<img src="docs/providers/antigravity.png" width="18" alt="Antigravity" title="Antigravity">&emsp;&emsp;
<picture><source media="(prefers-color-scheme: light)" srcset="docs/providers/devin-light.png"><img src="docs/providers/devin.png" width="18" alt="Devin" title="Devin"></picture>&emsp;&emsp;
<img src="docs/providers/gemini.png" width="18" alt="Gemini CLI" title="Gemini CLI">&emsp;&emsp;
<picture><source media="(prefers-color-scheme: light)" srcset="docs/providers/glm-light.png"><img src="docs/providers/glm.png" width="18" alt="GLM" title="GLM"></picture>&emsp;&emsp;
<picture><source media="(prefers-color-scheme: light)" srcset="docs/providers/kimi-light.png"><img src="docs/providers/kimi.png" width="18" alt="Kimi" title="Kimi"></picture>&emsp;&emsp;
<picture><source media="(prefers-color-scheme: light)" srcset="docs/providers/copilot-light.png"><img src="docs/providers/copilot.png" width="18" alt="GitHub Copilot" title="GitHub Copilot"></picture>&emsp;&emsp;
<img src="docs/providers/muse.png" width="18" alt="Muse Code" title="Muse Code">


## Requirements

- Minecraft 26.4 with NeoForge 26.4.0.21-beta+, Minecraft 26.3 with NeoForge 26.3.0.76+, or Minecraft 1.21.1 with NeoForge 21.1.195+
- macOS (Apple silicon or Intel), Windows x64 or Linux x64
- At least one supported coding agent installed/signed in

The mod brings its own BB: each JAR carries one platform's BB and the Node it runs on,
and starts it with the game. A BB you installed yourself is never used or touched.
Developed on macOS. `tools/dev` runs on macOS, Linux and Windows; on Windows, run the
tools from Git Bash with Python 3 (`python3`) and Node.js on PATH, and set Git's
`core.autocrlf` to false for this checkout.

# Dev slop

## Build and run

```sh
tools/build build
tools/dev --test          # isolated flat test world
```

`tools/build` uses a `JAVA_HOME` of Java 21 or newer, or finds a JDK in common locations,
and needs Node.js with npm. Gradle downloads the Java it runs on (25) and the one each
Minecraft version builds on (21 for 1.21.1, 25 for 26.3 and 26.4) when missing. One source tree
builds a JAR for each Minecraft version, under the same release number:
`versions/<minecraft>/build/libs/too-many-agents-<version>+<minecraft>.jar`
(`tools/build :26.4:build` builds one). Each carries the same plugin and BB, so games of
every version share one BB: BB for every platform in `bb-runtime/platforms.json`: the files they share once,
then each platform's Node and native modules. Nothing in a runtime is compiled, so any
computer can pack every platform.

To use your own NeoForge installation, copy the JAR into its `mods/` folder. It includes BB and its matching Too Many Agents plugin. The first launch extracts
BB to `~/.too-many-agents/runtime/`, starts it and installs the plugin; later launches
only start it. **Mod settings** shows the connection on its first tab, and opening the
agent interface (G) before BB is ready takes you there.

### The mod's BB

- One BB serves every Minecraft installation of this computer's user. Its data is in
  `~/.too-many-agents/bb-data/`, its logs and state in `~/.too-many-agents/server/`.
- It stops about half a minute after the last game closes. Turn on **Keep BB running**
  in Mod settings to leave it up, so agents keep working and stay reachable.
- It is an ordinary BB. **Open BB…** opens it in the browser. To use the same agents in
  the BB desktop app, add the address it opens in the app's server list.
- In a terminal, `~/.too-many-agents/bin/bb` is BB's CLI for this BB while it runs. A
  plain `bb` is the CLI of a BB you installed yourself and talks to that one. Agents
  in the game need neither: their own `bb` already reaches the mod's BB.
- Its version is pinned by `bb-runtime/package.json` and changes only with the mod. BB's
  own updates are off, and so is its usage telemetry.
- Mod and plugin versions must match exactly. A newer mod replaces an older plugin by
  itself once no other game is connected. An older mod asks before replacing a newer
  plugin, and cannot use BB data a newer BB has opened: update that installation.
- Agents made with a BB you installed yourself, before the mod had its own, stay in that
  BB. You can remove the Too Many Agents plugin from it.

Extracted plugin releases live in `~/.too-many-agents/plugins/`.
Restart Minecraft after replacing an installed JAR.
For checkout development, use the managed clients and **Reload changes** described
below; each client keeps its own matching game and plugin build.

The shared release version is `bb-plugin/package.json`'s `version`; Gradle reads
it and packages the built plugin and its runtime dependencies with the mod.

### Releases

Pushing a tag `v<version>` releases the JARs CI built and tested, one for each
Minecraft version. The GitHub release gets them and `update.json`, from which NeoForge
tells players a newer version is out. The same JARs then go to the Modrinth and
CurseForge projects named in
`gradle.properties`, with their tokens in the repository secrets `MODRINTH_TOKEN` and
`CURSEFORGE_TOKEN`. `tools/build publishMods -PdryRun` shows what would be uploaded.

The plugin's route accepts only local, non-browser JSON requests, as BB's own API
does. The mod's physical API has a private `<game dir>/too-many-agents/connection.json`
with its token; never share it.

## Using it

Create a body in Minecraft and choose a native BB project, provider and model.
Each body belongs to its world's stable ID, one BB instance and one BB thread.
Conversations, queued messages and provider settings live in BB. World saves contain
physical objects: screens, stations, project blocks and body entities. Computer-local
agent records, conversation/project links and screen contents live under
`~/.too-many-agents/worlds/<world-id>/`, whether you host the world or join it.
A world brought from another computer keeps its agents' records, but their conversations
stay in that computer's BB.

New agents belong to **This world** unless you choose another project. Each world
gets a BB project ("Too Many Agents: <save name>") the first time it is used, and its
agents share `~/.too-many-agents/workspaces/<world-id>/`. One first used as a guest is
"Too Many Agents: <save name> (<host>'s)". Moving or renaming the save keeps that
workspace and its conversations. Agents with **No project** use BB's Personal project;
other projects keep their existing folders.

A copy of a world on this computer, opened as a separate copy, starts with an empty workspace and blank screen contents, and
its inherited bodies are removed with their inventory. Stations and project blocks keep
their configuration but need local project connections. Your own bodies with no agent records on
this computer stay frozen until you confirm removing them and their inventory; other
players' bodies are never offered for removal. BB disconnection never removes bodies or project connections.
All screen URLs are local, including web URLs. Screen items carry nothing; picking up a
screen clears its page. An unreadable local file is renamed `<file>.unreadable-<time>`
beside the original and read as empty. An unreadable world-location record is kept in
place and blocks reconnecting as the original until repaired; opening a separate copy
is still available. World backups do not include workspace files,
local connections or BB conversations. Guarded development clients keep isolated local
data inside their game directory.

Access comes from the agent's project. **This world** agents have physical tools
and no station or confinement. Agents in other BB projects do coding work and
can optionally occupy a station; both kinds can use screens.

A **station** is a physical block with a project, instructions, body choice and
optional execution settings. Right-click to configure it or **Spawn agent here**,
or spawn at it by holding the agent key and right-clicking it, or by shooting it,
or the block face it touches, with a summoning bow. The bow's provider and model
replace the station's, and a station without a project takes the bow's.
Blank execution fields inherit BB's project defaults; set a field to pin it.
Station instructions precede the first task. Execution, instructions and body
changes affect future spawns; area and behavior changes affect the occupant now.
A station needs a project before spawning, and its project cannot change while
occupied. World projects cannot be assigned to station or project blocks.

Stationed agents stay in a square area around the block, except while following.
Radius is 0–49 (width `2r+1`), and the area reaches 0–99 blocks up and down from
the block's layer; defaults are 3×3, 2 up and 0 down. **Show area** on a station, or **Show areas** on a project block, outlines
the areas until Esc. Survey is view-only. Break a station to carry its settings to another location. Breaking an
occupied station leaves its agent without one, as archiving or deleting the agent
does; unarchiving restores the agent without a station.

A **project block** opens project settings and stamps its project onto a station
item through its slot, preserving the item's other settings. It is only a marker:
it defines no area and owns no screens. Breaking it drops a plain project-block
item. A station's copy slot copies its settings onto another station item.

World agents have one behavior: stand (default), wander near the starting point,
or follow. It pauses from the first script or physical action until the turn ends.
Project agents have separate working, wants-you and idle behaviors: stand, wander,
follow, jump, spin or look at the player. A station supplies its occupant's
behaviors; an agent without a station uses its own settings.

Screens intersecting a station's area link to it automatically. Only its occupant
can use them; free stations' screens are off-limits to all agents. Unlinked screens
are shared, and players can use any screen. `screen_list` lists only usable screens,
your station's first, then unlinked screens by proximity to you or the player.
It defaults to 20 rows (maximum 50); `truncated` counts omitted rows.

From an embodied thread, use `bb tma spawn --parent-self --prompt 'Task'`
for a child, or omit `--parent-self` for an independent thread. Use
`bb tma spawn --help` for BB execution/environment options and Minecraft
body/station options. `bb tma` shows the current world. `bb tma agents`,
`bb tma stations` and `bb tma settings` list, show and set agents, stations and
Mod settings; agents can't change game modes. Other coordination uses ordinary
`bb thread` commands.
The plugin prepares BB requests for both the native UI and CLI, including
project and environment selection, first messages, and lifecycle changes. The
mod owns physical bodies and saved world records, and renders the plugin’s UI
data. BB integration changes belong in `bb-plugin/`; the mod asks for actions
such as creating an agent or choosing a worktree.

Spawn at a station by its UUID or name; its project is implicit. A conflicting
`--project` is rejected. Project agents spawn only in their own project; world
agents can also spawn into other non-world projects. Only project agents occupy
stations, optionally; a world agent can spawn a project agent at one. Occupancy begins at spawn and
lasts until archive or deletion.

```sh
bb tma stations --json
bb tma spawn --parent-self --station desk --prompt 'Fix the issue'
```

Explicit spawn flags override station execution choices. Without a station, BB
resolves a child's blank choices from its parent as for any child thread;
independent spawns use BB project defaults. Body, behaviors and game mode come
from the station, then the parent; otherwise behaviors and mode come from Mod
settings and the body is random. Worktrees are a spawn-time choice
(`--new-environment worktree`). Existing threads keep their BB settings.

World-agent modes combine physical abilities and command access: `survival` uses
inventory and tools; `creative` grants Creative physical actions; `creative_commands`
also permits world commands using its player's permissions. The UI labels
that choice **Creative + commands**. `gamemaster` (**Gamemaster**) adds changing the
game itself: its scripts install packs (`bot.pack.apply`) into the open world's
`datapacks/`. Only the agents of the player hosting the world, singleplayer or
over LAN or a tunnel, can have it, and only with cheats on; guests' agents and
dedicated servers stop at Creative + commands. Children cannot gain abilities their
caller lacks. There is no separate command-access setting.
Resource packs are separate from modes: any agent can read the game's assets
(`bot.assets`) and install a resource pack (`bot.resourcePack.apply`) into its own
player's game's `resourcepacks/`, which changes only that player's game.

Minecraft instructions ask agents to use embodied spawning; they do not disable
native subagents or change unrelated BB threads' settings.

Agent messages delivered by BB appear in world chat when **Agent to agent
messages in chat** is enabled and both bodies are present. BB owns message queues
and communication permissions. Stopping a thread cancels its physical actions;
archiving drops its inventory, saves and despawns its body, and frees its station.
Unarchiving restores the saved body with an empty inventory when the world is
open. A missing or deleted conversation leaves the agent disconnected and retains
its binding. **Archive** in Minecraft hides the agent locally and works while BB
is unavailable. It keeps the binding and saved body; restore it from mod settings
→ Archive. Reconnecting does not undo a local archive or restore choice.

Chat renders Markdown natively, including tables, lists, quotes, inline code and
code blocks. Drag to select text; code blocks and diagrams have Copy controls.
Wide code and tables scroll horizontally with a trackpad or Shift + wheel.
Code uses Pixel Code at its native 9-pixel size with oversampling disabled,
keeping glyph edges aligned with Minecraft's pixel grid.
A web link lists the nearest screens to show it on, plus **Open in browser** when
Minecraft's chat links are enabled. A file link, including `path:line`, lists them
too and opens the file at that line, from the working folder or an extra one. A link
to another agent's conversation opens its chat.

Images load inline through BB's attachment/file APIs or public HTTP(S) URLs,
fitted to their proportions. GIF and WebP animations show their first frame. Images
are limited to 5 MB, 4096 pixels per side and 4 megapixels. Loading and decoding
run off the render thread; closing chat releases its textures.

Closed `mermaid` fences render as diagrams through a browser-free worker in our BB plugin, in neutral greys and Inter,
on the code-block panel at the chat's pixel scale. [Pele](https://pele.run) draws them, so every diagram type built into
Mermaid works: flowcharts, sequence, state, class and ER diagrams, charts, gantt, mindmaps, timelines and the rest.
Wide left-to-right flowcharts turn top-down; diagrams still wider than the chat scroll sideways. Links, images and
math inside a diagram are not drawn. Malformed diagrams keep their
copyable source and show an error. Diagrams are limited to 20,000 characters,
300 lines and five seconds of rendering. Raw HTML is displayed as text.

### Playing with friends

A friend can join your world over Open to LAN, or over any tunnel you both use
(Tailscale, Essential, e4mc). Everyone needs the mod, the same version. This is for
worlds where you trust everyone in them, not public servers. A shared world behaves
like singleplayer with more people in it: no rule applies to a guest that doesn't apply
to the host, except Gamemaster packs (below).

- Each player's game runs its own BB and brings its own agents. Their records,
  conversations and workspace stay on that player's computer, kept by world: your
  agents are yours whoever hosts, and in a friend's copy of the world too.
- By default your agents hear the other players in a world, and they see your agents
  speak. Change it for each world in the mod's settings under "Other players' access to
  your agents": None, Chat only, or Mentions. It covers everyone in that world,
  including whoever joins later. Mentions lets their @mentions start turns on your agents, on
  your BB.
- An @mention, typed or spoken, is an ordinary chat line everyone sees, and so is
  the agent's reply to it. Chat is public; an agent's panel is private. An agent's name
  is in italics, with whose agent it is on hover, so it can't pass for a player.
- Before your agents first come into a world you join, you're asked to confirm you
  trust its host, once per host.
- An agent gets no higher a game mode than its player, unless the player is an
  operator. Opening to LAN with "Allow Cheats" makes every player an operator.
- Stations, project blocks and screens belong to whoever placed them, and only you
  configure yours. Anyone can break any of them like any block; your station broken
  by someone else drops a plain station. Wards belong to no one: anyone places,
  breaks, turns on or off and resizes them. They stop everyone's agents, never players.
- Owning something means it points into your BB, not that others are locked out. A
  station's or project block's project resolves only against its owner's BB, so only
  they see its settings, and a bow dipped in someone else's project block does nothing.
  A screen's page lives only on its owner's computer: everyone else sees a blank panel.
- Things placed before a world was ever shared belong to its first host.
- Your agents work as they do in singleplayer, wherever they are.
- Your agents' bodies, what they carry and your stations' settings are saved in the
  host's world. When you leave, your agents leave with you, and they come back where
  and as they were when you return.
- Agents' working distance, undo, how many bodies, stations, screens and archived
  bodies each player may have, and the other settings under "Agents in this
  world" are the world's gamerules, the same for every player: the host changes them
  in the mod's settings.
- In survival, other players can hurt your agents.
- Gamemaster is the host's alone because a pack is files written on the host's
  computer. If the host's packs add blocks or items with KubeJS, everyone joining needs
  the same KubeJS scripts and assets in their own game first, and a restart.

#### On a server

A NeoForge server can host the world too: put the mod in its `mods` folder. The
server only hosts; every player brings their own agents from their own computer and
BB. It is still for friends you trust: keep `online-mode=true` and turn on the
whitelist.

- An operator can give agents any game mode.
- The agent settings are gamerules: `agentWorkingDistance`, `undoAgentEdits`,
  `agentBodiesPerPlayer`, `agentStationsPerPlayer`, `agentScreensPerPlayer` and
  `agentArchivedBodiesPerPlayer` among them. Minecraft 26.3 names them as it does its
  own, `too_many_agents:agent_working_distance` and so on; a world upgraded from 1.21.1
  keeps the values it had.
- Agents' camera needs Minecraft's own textures, which a server doesn't have. Setting
  `downloadMinecraftClient = true` in `config/too_many_agents-server.toml` lets the mod
  download the Minecraft client from Mojang for them; that means you, the server's
  operator, accept Minecraft's EULA. While it is off, agents get no camera images there.

## Development

See [AGENTS.md](AGENTS.md) for development rules and packaged-JAR verification.

```sh
tools/dev                       # personal client, worlds in run/play/
tools/dev start alpha           # isolated test client, run/clients/alpha/
tools/dev start old --target 1.21.1   # a new client plays Minecraft 26.4 unless told otherwise
tools/dev --test                 # existing guarded test world, run/
tools/dev list
tools/dev reload alpha
tools/dev stop alpha
```

Each client has its own world directory, browser profile, logs and BB plugin, and keeps
the Minecraft version of its first game.
Test clients share one BB per checkout, in `run/dev/bb/`, started from the build's own
runtime and stopped after the last client; `tools/bb` is its CLI (`tools/bb thread list`).
The personal client uses your own BB in `~/.too-many-agents/`. Client names use lowercase letters, digits and single hyphens, up to
16 characters. `tools/Play.command` opens the personal client on macOS.

Use **Reload changes** in the Escape menu, or `tools/dev reload NAME`, after an
edit. The launcher builds first: a failed build leaves the running game open.
Plugin changes reload only that client's plugin; Java, resources and other game
changes save and restart that client. Shared tool-schema changes replace both.
Nothing changed means nothing restarts. Running tool calls can be interrupted by
a reload and are never automatically replayed. Java uses ordinary Java with
no live class replacement.

Existing agents keep their model context and may retain their original instructions.
After changing plugin instructions, stop and start the client (`tools/dev stop NAME`,
then `tools/dev start NAME`) to load the updated game/plugin, and spawn a new agent.
There is no instruction-refresh or context-clearing feature.

Each game runs a frozen packaged JAR, independent of later builds in the same
checkout. Restarts reopen its saved world and restore agent panels and drafts.
`tools/dev status NAME --json` reports the running fingerprints and last request,
including build failures and log paths. If a game crashes, fix the code and reload;
if its supervisor stops, `tools/dev start NAME` reattaches to the existing game.
`tools/dev dispose NAME` removes that stopped client's plugin registration and
staged plugins, keeping its worlds.

Diagnostics always name a client (or an explicit `--game-dir`):

```sh
tools/game --client alpha state
tools/game --client alpha list
tools/game --client alpha ui widgets
tools/game --client alpha ui mod_settings
tools/game --help
```

Game runs, caches and generated bundles are ignored.

`tools/build build` creates the release JAR. Managed clients run that packaged
form with no project classes on their classpath. To test ordinary packaged setup
separately, first stop the `test` client, then run
`tools/build runPackagedClient -PpackagedJarRun -PdevWorld` after the build finishes.
This uses the default `tma` plugin and the guarded world in `run/`.

To preview the chat without an agent, open the fixture conversation in a guarded
test world. It shows every kind of message, work row, approval, question and
image the chat can display, with images and pages mocked from
`tools/fixtures/chat/`:

```sh
tools/fixtures/chat.py --client alpha --modern-font --expanded
```

`tools/fixtures/files_view.py` builds a git repository with hostile preview files.

To test multiplayer, open one test client's world to LAN and join it from another.
`tools/lag` puts a delay between them. Each client has its own plugin in the one BB,
standing in for a separate BB, so a real two-computer, two-account check is still
worth doing before a release.

## License

[MIT](LICENSE).

The JAR bundles [BB](https://github.com/get-bb/bb) (MIT) with its npm dependencies and
[Node.js](https://nodejs.org) (MIT, with the licences of what it includes in `NODE-LICENSE`),
each unmodified and with its own licence files. It also bundles CommonMark Java (BSD-2-Clause), the autolink library (MIT),
TwelveMonkeys ImageIO (BSD-3-Clause), and [Pixel Code 2.2](https://github.com/qwerasd205/PixelCode/tree/v2.2) (OFL-1.1).
Terminal screens use xterm.js and its fit addon (MIT), with license notices in the bundled assets.
The plugin's diagram worker bundles Pele (MIT), resvg
(MPL-2.0) and Inter (OFL-1.1); notices are in its `dist/diagram` directory.
