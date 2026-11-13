# Multiplayer

How Too Many Agents works with more than one player in a world.

## What it is

- Friends in a trusted world: plain Open to LAN, any tunnel the players choose (Tailscale, Essential, e4mc), or a dedicated server. We build no tunnel. Not for public servers.
- Every player brings their own agents from their own BB. Agents only ever come from a player's own client.
- A shared world behaves like singleplayer with more people in it. No rule applies to a guest that doesn't apply to the host, except who may change the game with packs (below).
- Singleplayer stays exactly as it is.

## Shape

- Every client runs the whole owner's half it runs in singleplayer: agent records, the BB link, panels. `AgentService` reaches the world through `World`.
- The host's `World` is `GameAccess`, in process. A guest's is `RemoteWorld`, which sends each call to the host over `Link` (JSON in split packets); `WorldServer` answers it by calling the same `GameAccess` methods for that player.
- So host and guest run the same world code; only the transport differs. Nothing in `GameAccess` is host-only except development controls and resolving a moved world.
- The world side has one owner entry per player. The host's is its own `AgentService`; a guest's is fed by what that guest publishes (its records and agent states).
- A request acts for the player who sent it. What is done for a body is done as that body's owner: the permissions its commands run with, who it respawns beside.
- Both sides must run the same version of the mod. The link channel carries the mod's version, so NeoForge refuses a mismatched connection on its own screen, naming the mod and both versions. A side without the mod connects, with no agents.

## Ownership

Ownership is not a permission system. It answers one question: whose BB does this thing point into?

- Every body, station, project block, screen and station item records the id of the player it belongs to, the world owner's included. Wards belong to no one.
- A blank owner means "saved before multiplayer". One function, `Stations.owner`, resolves it to the world's first host, recorded once in `world.json` and never changed; nothing else reads the saved value. A dedicated server's world has no owner unless it was a player's world first, and a blank there is no one's.
- A thing's owner is saved on the thing. A station's is in its block entity; the index copies it.
- The host tells each client which rows are theirs (`mine`). Clients and the plugin never work ownership out from ids or names. A player is not sent their own agents as other players' agents.
- A placed station is always a new one: it never keeps an id or occupant from its item.
- A station item's instructions, provider, model, permissions and project are its owner's. Anyone else holding it is left with its name and area, and it becomes theirs. A station broken by anyone but its owner drops a plain station.
- A station, project block or item names a project by its owner's reference, which resolves only against the BB of whoever uses it. A player keeps their references with their records for the world and sends them to the host with their projects, so a station keeps its project and colour whoever hosts. A rod dipped in another player's project block does nothing.
- World project: one per player, in that player's BB, keyed by the world's id.
- Screen: its page exists only on its owner's client and is never sent to anyone. Pages are saved with the owner's records for the world. Everyone else sees a blank panel. The host keeps where a screen is, its name and its lease; a guest's agents' screen calls are leased on the host and carried out on the guest's client.
- Settings for a station or project block, and a screen's page, are shown and edited only on their owner's client, because that is where the project and the page are.
- `world.json` also records once anyone joins from another client (`shared`), so its agents keep the instructions for shared worlds.

Accepted cost: opening your own pre-multiplayer world on a new account leaves its old stations as the first host's.

## Players and their agents

- A player's bodies are in the world only while they are. When they leave, cleanly or not, the host takes each body out whole and keeps it in the world's data: what it carries, its ender chest, experience, health, place and station. What it was doing ends as when a world closes; its conversation is untouched in its owner's BB. Each comes back where and as it was when they return. Their stations stay as blocks, without their occupants.
- An archived body is kept the same way: what it carries drops where it stands, and the rest stays in the world's data until its agent is restored, where and as it was.
- Anyone may break any station, project block, ward or screen, as any block.
- A ward applies to every agent and never to players. Anyone places, breaks, switches and resizes one.
- An agent plays with the lower of the game mode chosen for it and its player's own, unless its player is an operator or cheats are on. When that changes, the player and the agent are told once. This holds for every player, alone or not.
- Changing the game itself, Gamemaster mode's packs, is only for the agents of the player whose own game hosts the world, with cheats on. Guests' agents stop at Creative + commands, and on a dedicated server no one's go further. This is the one rule a guest has that the host doesn't, on purpose: a pack is files written on the host's computer.
- A pack's KubeJS startup scripts and assets are installed only in the host's game: friends joining a world whose packs add blocks or items need the same KubeJS scripts and assets in their own game first, and a restart.
- As for players in vanilla: command, structure and jigsaw blocks, and the contents of spawners, signs and lecterns in a plan, need a creative body whose player is an operator.
- An agent's chat name is in italics, with whose agent it is on hover, so it can't pass for a player.

## A player's records for a world

- Everything a player keeps about a world is in one folder per world id on their computer, `worlds/<id>`, whether they host it or join it: agent records, the listen setting, screen pages, project references, the hosts they accepted. The world project's folder is `workspaces/<id>`.
- A friend's copy of a world has the same id. So your agents are recognised in it, and when you and a friend swap who hosts.
- The same agent may have a body in each copy. Its record names the body it last used. In a copy that never made that body, the body is lost there: opening the agent's chat gives it back the body this copy made for it, or a new one beside you. Going back works the same way. Nothing is removed.
- Before your agents first come into a world you join, you're warned to play only with people you trust: once for each host, known by the proof it gives (`WorldServer.hello`), which a copy of the save shares. Another world claiming the same id is a new host and is asked about again. Accepted, it shares your records for that id, as any host you trust does.

## Who an agent listens to

One setting per world, in Mod settings: "Other players in this world". It is each player's own choice about their own agents, saved with their agent records for that world, and covers everyone in it, later joiners included.

- Not heard: other players' chat and their agents' speech never reach your agents, and they don't see or hear yours.
- Heard (default): your agents hear them and their agents; they see your agents speak and get their whispers.
- Answered: your agents also answer their @mentions, each a turn on your BB.

An @mention, typed or spoken, is an ordinary chat line that everyone sees; the agent it names takes it as said to it, and its reply is said in chat too, to everyone who hears it. Chat is public. What is private is an agent's panel, and a whisper an agent sends one player.

Always the owner's alone: the agent's panel and history, approvals and questions, the body's inventory.

## The world's settings

The world's gamerules, the same for every player, the host and a solo player too. A hosting player changes them in Mod settings under "Agents in this world"; anyone may with `/gamerule` where they may use it.

- `agentBodiesPerPlayer` (64), `agentStationsPerPlayer` (64), `agentScreensPerPlayer` (64): a refusal says the rule's current value.
- `agentArchivedBodiesPerPlayer` (128): archiving is never refused. Past the limit the oldest archived body is forgotten, and its agent gets a fresh body beside its player when restored.
- `agentWorkingDistance`, `undoAgentEdits`, `agentKeepInventory`, `agentRespawnLikePlayers`, `hostilesHuntAgents`.

## What the host still checks

Not rules about guests; these keep the world's records honest and the host running.

- A request must name the sender's own agent and body. A body is an agent's only if this world made it and recorded it for that agent and player.
- The host chooses body ids. A body made again under an old id reuses only an id this world recorded for that player's agent.
- Requests are rate limited per player, with work that holds the server thread costing more. Events (stops, closes, publishes) are never dropped.
- `Link` bounds a message's size (4 MiB), nesting depth and unfinished parts, so a malformed message can't crash the host. A message too large to send fails at once as not sent.
- The tool queue, loaded terrain and waiting camera images are shared fairly between the players using them.

## Dedicated servers

A dedicated server is only a host: it runs the world side and no agents, BB, local bridge or browser. Every player joins as a guest and brings their own agents. Nothing the server loads names a client class.

- There is no host player. The world settings are set with `/gamerule`.
- Agents' camera images need Minecraft's own textures and models, which a server doesn't have. `config/too_many_agents-server.toml` has `downloadMinecraftClient`, off by default. Turning it on is the operator accepting Minecraft's EULA: the mod then downloads that version's client from Mojang, checked against Mojang's checksum, and reads its assets from there. While it is off, a camera call answers that the camera is off and where to turn it on.
- Who may join is the server's own business: keep `online-mode=true` and use a whitelist.

## Left out

- Watching each other's screens. Wanted, later.
- World-owned or always-on agents, and anything for public servers. A separate project.

## Testing

- Manual, in test clients: two players in one world, see the `minecraft-dev` skill. `tools/lag` puts a delay between two test clients.
- Each test client has its own plugin in the one BB, which stands in for a separate BB. The real two-computer, two-account check is the user's.
