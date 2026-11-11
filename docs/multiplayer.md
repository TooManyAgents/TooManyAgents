# Multiplayer push

Working notes for the `multiplayer` branch. Delete when the work lands.

## What we're building

- Friends in a trusted world: plain Open to LAN, or any tunnel the players choose (Tailscale, Essential, e4mc). We build no tunnel. Not for public servers.
- Every player brings their own agents from their own BB. Agents only ever come from an owner's side.
- Singleplayer stays exactly as it is, or better.

## Shape

- Every client runs the whole owner's half it runs in singleplayer: agent records, the BB link, panels. `AgentService` reaches the world through `World`.
- The host's `World` is `GameAccess`, in process. A guest's is `RemoteWorld`, which sends each call to the host over `Link` (JSON in split packets); `WorldServer` answers it by calling the same `GameAccess` methods as that player.
- So host and guest run the same world code; only the transport differs. Nothing in `GameAccess` is host-only except development controls and resolving a moved world.
- The world side has owners. The host's is its own `AgentService`; a guest's is fed by what that guest publishes (its records and agent states).
- A request acts as the player who sent it. What is done for a body is done as that body's owner: the player it follows, the permissions its commands run with, who it respawns beside.
- The owner's half must not depend on UI.

## What the host checks

The host's world decides what a guest may do; nothing relies on the guest's client behaving.

- A body is an agent's only if this world made it: `AgentLocations` records it for the same agent and owner its tags name. Tags put on another mob count for nothing.
- A request naming a body must name the sender's own. A loaded body carries its owner; one that isn't loaded is checked against the owner saved with its last known place.
- A request naming an agent must name one of the sender's own. Whose an agent is comes from what the host knows itself: the bodies it recorded, stations' occupants, bodies being made, the host's own records; never another guest's claims.
- A body made again under an old id (recovery, respawn) reuses only an id recorded for that player's agent, or whose death names them. A stored body comes back only once, never while that id is in the world or last seen in another dimension, and its signature covers its dimension.
- A body runs only on its owner's published state. An agent gets no higher a game mode than its owner's own, unless the owner is an operator. This holds for every owner, the host included, and needs no host player, so a dedicated server can apply it. The owner's side applies the same cap (`BodySettings.cap`): pickers grey out higher modes, spawns and changes above it are refused, and a recorded mode above it is lowered, so the panel shows what the body does.
- As for players: command, structure and jigsaw blocks, and the contents of spawners, signs and lecterns in a plan, need a creative body whose owner is an operator. Otherwise builds leave them, and never break them.
- Guests' agents see only near their bodies: capturing or comparing a plan, and the camera, stay within the working distance, a camera's viewpoint must be in sight of the body, and captured blocks carry only what players' clients are shown (a sign's text, not a chest's contents). The host's agents, operators' and an unshared world's see anywhere.
- A body follows only its owner. A guest's spawn goes within 16 blocks of the player, or where their own rod's cast landed, and the body appears only at a spot in sight of the player, the parent body or the landing: never behind a wall.
- At most 64 bodies per guest in a world, not counting lost or stored ones (a world's own player has no limit); 256 agents per published state. Body, station and screen names hold no control, formatting or invisible reordering characters. An agent's chat name is in italics, with whose agent it is on hover, so it can't pass for a player.
- Fair shares: the tool queue, loaded terrain and waiting camera images are split between the players using them. Each guest's requests and events are rate limited.
- What a guest publishes is bounded and reduced to known fields before the host keeps it; messages nest at most 64 deep. One guest can make the host hold at most 16 unfinished messages of 4 MiB.
- A screen call's thread must be its agent's, as the guest published it, and no other owner's. A guest's call holds the screen's lease no longer than the longest call, even if its client never says it ended.
- Undo never changes a block inside a ward placed since.
- A door, bed or tall plant's second cell answers to the same rules as the first. Another player's schematic file may unpack to at most 8 MB.

What a guest's client checks itself: a message from another player reaches its agent only at the level it set (the host only passes it on); a rod's landing summons only for a cast it sent; its records for a world are keyed by that host's proof of the world, so another host claiming the same world id gets a separate folder.

Still trusted: restoring a stored body spawns the entity data the guest's client kept, signed by this world for that player, body and dimension.

## The world's settings

These are the world's game rules, for every player's agents: how far agents see and keep terrain loaded (`agentWorkingDistance`), whether creative turns can be undone (`undoAgentEdits`), and the other agent rules. A hosting player changes them in Mod settings; anyone may with `/gamerule` where they may use it. Guests see them in the world info's `hostSettings`. The world's tool queue, loaded-area and camera limits are shared fairly by all players.

The host or an operator can clear an absent player's agents with `/agents remove-player <name>`: their bodies drop what they carried and go (unloaded ones as their area next loads), and their stations are freed. Their agents come back beside them when they return. The host or an operator may also break an occupied station whose owner is away; its agent is then simply without a station.

## Dedicated servers

A dedicated server is only a host: it runs the world side (`TooManyAgents`, `GameAccess`, `WorldServer`) and no agents, BB, local bridge or browser. Every player joins as a guest and brings their own agents. The client half lives in `TooManyAgentsClient`, NeoForge's client-only entry, so nothing the server loads names a client class.

- There is no host player. What the host may do in a player's world, an operator (permission level 2) may do here: break anyone's stations, project blocks, wards and screens, change wards, `/agents remove-player`, give agents any game mode, and see anywhere. Every player's bodies are tagged and counted against the body limit.
- The world settings are its game rules, set with `/gamerule`.
- Agents' camera images need Minecraft's own textures and models, which a server doesn't have. `config/too_many_agents-server.toml` has `downloadMinecraftClient`, off by default. Turning it on is the operator accepting Minecraft's EULA: the mod then downloads that version's client from Mojang (version list and file checked against Mojang's own checksum) into `too-many-agents/` in the server's folder and reads its assets from there. Until then a camera call answers that the camera is off and where to turn it on; the server says so once as it starts.
- Who may join is the server's own business: keep `online-mode=true` and use a whitelist. Commands from the local bridge stay refused for guests; RCON is the server's console.
- Not tracked: where a world's folder is, since a server's world doesn't move between saves.

## Ownership

Bodies, stations, project blocks, wards and screens belong to whoever placed them.

- The world's owner is the player who first hosted it, recorded in its `world.json`. A dedicated server's world has none, unless it was a player's world first.
- Body: every other player's body is tagged with its owner's player id, and recorded with it. The world owner's are untagged, so they stay theirs whatever account opens the world; on a world with no owner, an untagged body is no one's: frozen, and removable by an operator.
- A body whose owner is offline stays in the world, frozen, and comes back to life when they rejoin. It is never offered for removal as unowned.
- Station: everyone sees the block, name, area, color and occupant. Settings, instructions, project link and spawning are the placer's alone, not the host's or an op's, since its project lives in the placer's BB. The index records who placed each station; none recorded means the world's owner, or no one. While a guest is away, their stations keep the project and color they last had.
- Project block: configured by its placer alone, like a station.
- Breaking a station, project block or ward: its placer, the host (it's their world, and a guest may never return), or an op.
- Project block and rod: a project reference resolves only against the BB of whoever uses it. Dipping a rod resolves the block's project in the dipper's BB.
- World project: one per player, in that player's BB, keyed by the world's id.
- Ward: applies to every agent, whoever owns it. Placer, host or op configures it.
- Screen: its page exists only on the owner's client. Its address, who opened it and its threads are never sent to anyone; a guest's are kept under `joined/<world id>` on its own computer. Everyone else sees a blank, inert panel labelled whose it is ("alpha's screen"), and the name of the agent holding its lease.
- Screen: only its owner places, names, navigates and powers it off, and only the owner's agents use it. The host keeps where it is, its name and its lease; a guest's agents' calls are resolved and leased on the host and carried out on the guest's client. A screen links only to a station of the same owner.
- Breaking a screen: its owner, the host or an op, as for a station. Anyone else's sneak-mining never cracks it.

## Who an agent listens to

Set by the owner on their own client, per player: none, talk, or direct. Default is the owner only. No filtering of signs or books.

- none: their chat never reaches your agents, nor does what their agents say; they don't see your agents' speech bubbles or chat. They still see the card and whose agent it is.
- talk: your agents hear them and their agents, and they see your agents' speech bubbles and chat.
- direct: they can also address one of your agents by name, which arrives in its conversation marked as theirs.

The host applies the levels, from what each owner publishes.

Always owner-only: the agent's panel and history, approvals and questions, the body's inventory.

## Left out

- Watching each other's screens. Wanted, later.
- A screen still pops off when anyone breaks the block it hangs on, like a painting.
- A host or op in survival can't mine an absent player's occupied station; creative, or `/agents remove-player` first.
- World-owned or always-on agents, and anything for public servers. A separate project.

## Testing

- Manual, in test clients: two players in one world, see the `minecraft-dev` skill.
- No evals for this push. They test models as world agents, not this.
- Game agents for testing can run on Haiku.
- `tools/lag` puts a delay between two test clients.
- Each test client has its own plugin in the one BB, which stands in for a separate BB. The real two-computer, two-account check is the user's, at the end.
- Measure scripts over a slowed link early: per-call latency and large payloads are the likeliest design risks.
