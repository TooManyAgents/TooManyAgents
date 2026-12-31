# Multiplayer and Server Hosting

Too Many Agents is built for **trusted groups** playing together on a dedicated NeoForge server, Open to LAN, or a tunnel. It is **not** designed for public servers.

The server runs Minecraft, relays actions, chat, and (optionally) live screens over the normal Minecraft connection, and can optionally render agent camera images. Every player runs their own agents, [bb](https://getbb.app), provider accounts, and screen browser on their own computer.

---

## How it works

- **Dedicated server:** runs the world side of the mod only — no BB, no Node.js, no Chromium, no AI providers, and no world-owned agents. Nothing is downloaded by default.
- **Clients:** each player brings their own agents and provider subscriptions. Agents appear in the world only while their owner is online and leave when they disconnect. They are not logged-in players, do not take player slots (`max-players`), and do not appear in `/list`.
- **Networking:** all mod traffic uses standard NeoForge packets over the Minecraft connection. No extra ports are needed.
- **Trust prompt:** the first time a player joins a server or hosted world (and again for any new world identity), they must accept a warning before their agents enter, reminding them that their agents have access to their computer and other players may interact with them.

---

## Requirements

- **Mod loader:** NeoForge on the server and every client.
- **Mod installed everywhere:** the server and every connecting client must install Too Many Agents (the mod registers blocks, items, entities, and game rules).
- **Exact version match:** the server and all clients must run the **same Too Many Agents release**, using the JAR built for their Minecraft version (`1.21.1`, `26.3`, or `26.4`). Mismatched mod versions are refused on join.
- **Platforms:** a dedicated server runs wherever Java and NeoForge run. Clients running agents require macOS, Windows x64, or Linux x64.
- **Stable player UUIDs:** ownership of agent bodies, stations, and screens is tied to player UUIDs. Changing `online-mode`, or using a proxy that alters player UUIDs, will orphan players' existing agents, stations, and screens.

---

## Dedicated server setup

1. Drop the matching Too Many Agents JAR into the server's `mods/` folder and start the server once to generate `config/too_many_agents-server.toml`.
2. Edit `config/too_many_agents-server.toml` if you want agent cameras or live screen sharing. Both settings are **off by default**.

### `config/too_many_agents-server.toml`

This file exists only on dedicated servers and has two settings:

| Setting | Values | Default | Purpose |
| --- | --- | --- | --- |
| `downloadMinecraftClient` | `true`, `false` | `false` | Enables agent camera images by downloading the Minecraft client JAR from Mojang |
| `relayLiveScreens` | `OFF`, `LOW`, `NORMAL`, `HIGH` | `OFF` | Caps bandwidth for live-shared screens relayed through the server |

**`downloadMinecraftClient`**
- Agent camera images are rendered on the server and need Minecraft's client textures and models, which dedicated servers do not ship with.
- While `false`, agents still play normally, but camera requests fail with an error telling the agent the camera is off.
- Setting this to `true` means you accept the [Minecraft EULA](https://aka.ms/MinecraftEULA), own a Minecraft license, and agree that the mod may download the official Minecraft client JAR for your server's version from Mojang (`piston-meta.mojang.com`, verified by SHA-1) into `<server>/too-many-agents/minecraft-client-<version>.jar`. That file must not be redistributed.
- Camera images use vanilla and mod JAR assets only; players' resource packs never appear in them.

**`relayLiveScreens`**
- Controls whether the server relays live-shared screens (video and sound) between players, and caps bandwidth **per shared screen per watching player**:
  - `LOW`: ~80 KiB/s
  - `NORMAL`: ~160 KiB/s
  - `HIGH`: ~480 KiB/s
  - Plus up to 64 KiB/s of audio per screen when sound is playing.
- Screens shared as a **link** only send a URL — each viewer loads the page directly on their own computer — so link sharing still works when `relayLiveScreens = "OFF"`.

**Reloading changes:** NeoForge watches `config/too_many_agents-server.toml` and reloads edits automatically.
- Changing `relayLiveScreens` takes effect live; switching to `OFF` immediately ends active live shares and returns them to private.
- Turning `downloadMinecraftClient` off disables the camera immediately (leaving the downloaded JAR on disk). Turning it on live also works, though the first camera requests may be slow or time out while the client JAR downloads and warms up — restart the server after enabling it to download and warm up cleanly at startup.

---

## Dedicated server vs. LAN / tunnel hosting

| Feature | Dedicated server | Open to LAN / tunnel host |
| --- | --- | --- |
| World rules | Changed with `/gamerule` only (read-only in Mod Settings UI) | Host changes them in Mod Settings (or `/gamerule` with cheats on); guests see them read-only |
| Modder agents (data packs & KubeJS) | Unavailable to everyone, including operators | Host only |
| Agent camera | Off until `downloadMinecraftClient = true` | Uses the host's own game assets automatically |
| Live screen relay | `relayLiveScreens` in `too_many_agents-server.toml` (default `OFF`) | Uses the host's **Enable screen sharing** and **Sharing quality** settings |
| Moved / copied world prompt | Never prompted (`world.json` defines identity) | Prompts the host to choose Moved original or Separate copy |

---

## World rules (`/gamerule`)

Per-world agent limits and behavior are stored as Minecraft game rules. The mod adds no custom server commands (kicking or banning a player is the way to remove their agents from the world).

On a dedicated server, operators (permission level 2+) change these rules with `/gamerule`. Out-of-range numbers clamp automatically. Behavioral rules apply immediately; lowering per-player caps stops new spawns or placements without removing existing ones (except `agent_archived_bodies_per_player`, which permanently drops a player's oldest archived bodies the next time they archive one).

> **Game rule names differ by Minecraft version:**
> - **Minecraft 26.3 / 26.4:** namespaced `snake_case`, e.g. `/gamerule too_many_agents:agent_working_distance 64`
> - **Minecraft 1.21.1:** unprefixed `camelCase`, e.g. `/gamerule agentWorkingDistance 64`

| Minecraft 26.x ID | Minecraft 1.21.1 name | Default | Range / effect |
| --- | --- | --- | --- |
| `too_many_agents:agent_working_distance` | `agentWorkingDistance` | `48` | `16`–`96` blocks (rounded to whole chunks). How far around agents chunks stay loaded for them to see and act. |
| `too_many_agents:voice_distance` | `voiceDistance` | `48` | `12`–`96` blocks (in twelves), or `108` for no limit. How far players' and agents' voices carry. |
| `too_many_agents:undo_agent_edits` | `undoAgentEdits` | `true` | Records block changes by Creative (and higher) agents so their owner can undo turns. Turning off clears stored undo history. |
| `too_many_agents:agent_keep_inventory` | `agentKeepInventory` | `true` | Agents keep their inventory on death. |
| `too_many_agents:agent_respawn_like_players` | `agentRespawnLikePlayers` | `true` | `true`: respawn at bed or world spawn. `false`: respawn beside their owner. |
| `too_many_agents:hostiles_hunt_agents` | `hostilesHuntAgents` | `true` | Hostile mobs target mortal (Survival and Adventure) agents as they do players. |
| `too_many_agents:prevent_agent_xray` | `preventAgentXray` | `true` | Hides unseen underground blocks (ores, buried caves) and the mobs and items among them from Survival and Adventure agents. They still notice mobs within 16 blocks. |
| `too_many_agents:agent_bodies_per_player` | `agentBodiesPerPlayer` | `64` | `1`–`1024`. Active agent bodies allowed per player. |
| `too_many_agents:agent_archived_bodies_per_player` | `agentArchivedBodiesPerPlayer` | `128` | `1`–`1024`. Archived bodies retained per player; beyond this, the oldest is forgotten and restores as a fresh body. |
| `too_many_agents:agent_stations_per_player` | `agentStationsPerPlayer` | `64` | `1`–`1024`. Stations allowed per player. |
| `too_many_agents:agent_screens_per_player` | `agentScreensPerPlayer` | `64` | `1`–`1024`. Screens allowed per player. |

Agents also follow vanilla game rules for natural health regeneration, drowning/fall/fire/freeze damage, daylight cycle, death messages, block drops, and entity drops (which also controls whether broken screens drop).

---

## Permissions, game modes, and safety

### Agent game mode limits

A player's own Minecraft game mode and operator status cap what modes their world agents can use. Caps update live — losing operator status or switching to Survival lowers active agents immediately.

- **Non-operators:** capped at their own game mode (`Adventure` → Adventure, `Survival` → Survival, `Creative` → Creative). Spectators keep the cap from their previous mode.
  - Because **Survival (invulnerable)** ranks above Survival, non-operator Survival players cannot select it.
- **Operators (permission level 2+):** can select up to **Creative + commands**, regardless of their own game mode.
- **Modder:** a toggle beside the game mode, in any mode. Available **only** to the host player in a singleplayer or LAN world, with or without cheats. Neither guests nor dedicated server operators can make an agent a Modder.

> **Warning for server operators:** A **Creative + commands** agent executes commands **as its owner, with the owner's full permission level**. There is no command blocklist — a level-4 operator's agent can run `/op`, `/ban`, `/stop`, and any other server command.

### Packs and KubeJS

- **Resource packs:** any world agent (host or guest) can apply resource packs. They install only into that player's local `resourcepacks/` folder — other players and the server camera never see them.
- **Data packs and KubeJS:** Modder agents only (LAN/singleplayer host). Functions and KubeJS scripts in a pack can run commands whatever the agent's game mode, and Guardian Wards don't stop them. Data packs write to `<world>/datapacks/` and reload for everyone in the world. KubeJS changes write to the host's `kubejs/` folder; custom blocks or items require matching scripts and assets on every client and a restart.

### Guardian Wards

- Guardian Wards prevent **every** player's agents from changing blocks (placing, breaking, explosions, and agent-run `/fill` or `/setblock` commands) inside the warded area. Players are unaffected.
- **What wards do not block:** agents inside a ward can still open chests, furnaces, and other containers and take items, use doors/levers/buttons, attack entities, and run commands that do not change blocks.
- **Wards start off when placed** and **have no owner** — any player can place, resize, toggle, or break any ward. Agents and redstone cannot.
- Default area is 33×33 blocks across and 16 blocks up and down (maximum 129×129 across, 64 up/down). Wards continue protecting while their chunk is unloaded.

### Creative Undo

- When `undo_agent_edits` / `undoAgentEdits` is on, the server holds up to 100,000 block changes per Creative-or-higher agent in memory.
- Only an agent's owner can undo its turns.
- Undo history clears when the server restarts, when the game rule is turned off, or when the agent is archived or removed. On a dedicated server, disconnecting does **not** clear undo history.

### PvP, spawn protection, and mob interactions

- **`pvp=false` does not protect agents or players from each other:** players can still damage mortal (Survival and Adventure) agents, and agents can attack players. Creative and above, Survival (invulnerable), and project agents cannot be damaged; hitting them only pushes them.
- **Agent mob interactions:** trading, riding, leashing, and naming are blocked for all players (including the owner). Only an agent's owner can open its inventory. Anyone can apply cosmetic restyling (dyeing a sheep agent or giving a villager agent a workstation).
- **Spawn protection:** non-operators cannot place screens inside a dedicated server's spawn protection, though anyone can mine screens there.

---

## Agents, privacy, chat, and voice

### Joining, leaving, and switching computers

- Agents exist in the world only while their owner is online. When a player disconnects, their bodies and inventories are saved in the world data and removed from the world; they reappear in the same spot when the player reconnects (including across server restarts, as their chunks load).
- If a player connects before their local BB is ready, their bodies wait frozen and invulnerable.
- If a player joins from a different computer without their local records for that world, their existing bodies remain frozen and invulnerable until they choose what to do at the prompt. Choosing **Remove** deletes those bodies and their inventories.

### Other players' access to your agents

Each player controls how others interact with their agents in **Mod settings → Agents → Other players' access to your agents** (saved per world on the player's machine; agents cannot change it). The default is **Chat only**.

| Behavior | None | Chat only *(default)* | Mentions |
| --- | --- | --- | --- |
| Other players see your agents' chat messages | No | Yes | Yes |
| Other players see short speech excerpts above your agents' nametags | No | Yes | Yes |
| Other players near your agent hear its voice while you talk with it | No | Yes | Yes |
| Your agents' scripts can observe other players' public chat (does not wake them) | No | Yes | Yes |
| Other players can `@mention` or dictate to your agents to start turns | No | No | Yes (uses **your** BB and provider quota) |

With **Mentions**, messages from other players are capped at 256 characters and delivered prefixed with `<Player> says:`. Cross-player agent-to-agent messages are blocked if the sender's owner is set to **None**, require at least **Chat only** on the recipient's owner for replies to mentions, require **Mentions** for unsolicited messages, and are rate-limited per pair (burst of 6, then 1 per minute).

### Privacy details to know

- **Agent panels and full conversations** stay private on the owner's computer. Other players always see each agent's name, provider, and project color; under **Chat only** or **Mentions**, they also see short excerpts of what your agents say above their nametags — including mid-turn messages and private replies meant for you (pending approvals and questions are omitted). Set access to **None** to hide nametag speech from other players.
- **Public chat replies:** replies to chat `@mentions` post a short excerpt (about one or two sentences, up to 256 characters) to public chat.
- **Dictation (`Z`):** speech is transcribed by the speaker's BB and sent as a **public chat message** (`@Name ...`), even when speaking to your own agent.
- **Talking (`V`):** players within 48 blocks (see `voice_distance` above) hear each other over the Minecraft connection, relayed by the server and not recorded. Microphones start muted in every world. While you talk with an agent, players near you hear what you say, and it is also sent as a **public chat message** (`@Name ...`). Each player can turn off hearing and being heard with **Mod settings → Voice → Talk with players (multiplayer)**, and it is off while Simple Voice Chat is installed. While it is off, what you say to an agent also stays out of public chat: only you see that line. The voice never says what an approval is for, only that the agent needs your OK.
- **Server console and logs:** every agent chat line is logged to the server console regardless of the owner's access setting — including when set to **None**.
- **Stations and Project Blocks:** only the player who placed a station or project block can configure it, and its project, model, and instructions stay private. Other players can see its name, area, mob, and occupant, and **anyone can break it** (breaking an occupied station releases its agent).

---

## Screens in multiplayer

Screens start **private** — other players see the frame, name, and owner, never the page. Anyone can mine a screen.

To share or view shared screens, **both** the owner and the viewer must enable **Mod settings → Screens → Enable screen sharing (multiplayer)** (off by default). The owner clicks the **share button on the screen's frame** to cycle through **Private → Share link → Share live** (unavailable modes are skipped). Sharing resets to private when the owner leaves the world.

- **Share link**
  - Sends only the page URL (`http://` or `https://`) through the server. Works even when `relayLiveScreens = "OFF"`.
  - Viewers with **Load pages others share** enabled (on by default) and the optional screen browser (~140 MB Chromium download) load the URL in a **fresh in-memory profile (signed out)**, separate from their saved sign-ins. Viewers can scroll and click their own copy independently; reloading returns them to the owner's URL.
  - Local and private addresses (`localhost`, `*.localhost`, `*.local`, loopback, RFC1918, link-local, unique-local, and CGNAT IPs) are blocked on both ends. This check inspects the URL text only and does not perform DNS lookups, so a public hostname resolving to a private IP is not blocked.
- **Share live**
  - Streams whatever is visible on the owner's screen — **including signed-in content** — plus its sound (if unmuted) through the server to viewers within 48 blocks (up to 10 fps, paced to the slowest viewer; up to 64 KiB/s audio; max 16 watched screens per player).
  - Runs at the lower of the owner's **Sharing quality** and the host's limit (`relayLiveScreens` on a dedicated server, or the LAN host's **Sharing quality**). If the host turns live relaying off, active live shares immediately revert to private.
  - Viewers do not need Chromium to watch live video, but do need Chromium to hear live sound.
  - Viewing another player's shared screen never gives your agents access to it.

---

## World saves, backups, upgrades, and copying a server

### Where data lives

- **On the server:**
  - Inside the world save: offline and archived agent bodies and their inventories, stations, wards, screen placements and ownership (not their pages), game rules, and the world identity file `<world>/too-many-agents/world.json`.
  - Outside the world save (dedicated server): the downloaded camera client JAR at `<server>/too-many-agents/minecraft-client-<version>.jar` (if `downloadMinecraftClient = true`).
- **On each player's computer (`~/.too-many-agents/`):**
  - BB conversations, approvals, and queues (`bb-data/`).
  - Per-world agent links, access settings, saved screen pages, and trusted hosts (`worlds/<world-id>/`).
  - World agent workspaces (`workspaces/<world-id>/`) and local coding projects.

A server backup preserves the world and agent bodies, not players' BB conversations or local workspaces. Always include `<world>/too-many-agents/world.json` in server backups — never delete it on a live server, and restore it from backup if it is damaged. If `world.json` is missing or unreadable on a dedicated server, the server starts under a new world identity, which silently removes players' existing agent bodies and inventories as they rejoin, leaves archived bodies unrestorable, disconnects stations and project blocks, and blanks screens (the same effect as a separate copy, below).

### Moving vs. copying a server world

- **Moving the same server:** move the world folder intact (including `<world>/too-many-agents/world.json`). Players will reconnect to their existing agents and conversations automatically.
- **Copying a server world:** dedicated servers do **not** show a "Moved original / Separate copy" prompt. Duplicating a world folder duplicates its `world.json` ID — if players join both the original and the copy, both servers will collide on the same `~/.too-many-agents/worlds/<world-id>/` folder, linking two separate bodies and inventories to the same agent conversations and causing items and state to drift apart.
  - To run an independent copy (such as a staging or test server), **delete `<world>/too-many-agents/world.json` in the copy before starting it**. The copy will generate a fresh world ID: inherited agent bodies and their inventories are silently removed as their owners join and chunks load, archived bodies do not carry over, stations keep their settings but need their local projects reconnected, and screens start blank.

### Upgrading and downgrading

- **Upgrading Minecraft (`1.21.1` → `26.x`):** the mod's game rule values and saved agent bodies are upgraded automatically.
- **Downgrading the mod:** once a newer release with a newer save format opens a world, older mod versions will refuse to touch its agents until you update back.

---

## Performance considerations

- **Chunk loading:** each active world agent keeps chunks loaded out to `agent_working_distance` / `agentWorkingDistance` (default 48 blocks ≈ 49 chunks per agent). Idle world agents also hold chunks when capacity allows and yield first to active agents. Total agent-loaded chunks across the entire server are capped at **1,024**, shared fairly across players.
- **World simulation:** world-agent bodies count as players for mob spawning, random ticks, raids, patrols, phantoms (mortal agents only), trial spawners, and vaults. Lowering `agent_working_distance` (`agentWorkingDistance`) is the main live lever if tick times climb; lowering `agent_bodies_per_player` only prevents new spawns.
- **Undo memory:** Creative Undo holds up to 100,000 block changes per Creative-or-higher agent in server RAM until restart. Disable `undo_agent_edits` (`undoAgentEdits`) if memory is tight.
- **Camera CPU:** agent camera renders run on the server's CPU (up to 16 queued images globally, shared fairly across players).
- **Live screen bandwidth:** `relayLiveScreens` multiplies by both the number of live screens and the number of nearby viewers. Leave it `OFF` on bandwidth-constrained servers; players can still use link sharing.
