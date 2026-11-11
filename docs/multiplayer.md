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

- A request naming a body must name the sender's own. A loaded body carries its owner; one that isn't loaded is checked against the owner saved with its last known place.
- A request naming an agent must name one of the sender's own, from the records it publishes. A new agent's id may not be one another owner's records or any body in the world already uses.
- A body runs only on its owner's published state. An agent gets no higher a game mode than its owner's own, unless the owner is an operator. This holds for every owner, the host included, and needs no host player, so a dedicated server can apply it. The owner's side applies the same cap (`BodySettings.cap`): pickers grey out higher modes, spawns and changes above it are refused, and a recorded mode above it is lowered, so the panel shows what the body does.
- One guest can make the host hold at most 16 unfinished messages of 4 MiB.
- A screen call's thread must be its agent's, as the guest published it, and no other owner's. A guest's call holds the screen's lease no longer than the longest call, even if its client never says it ended.

Still trusted: restoring a stored body spawns the entity data the guest's client kept.

## The host's settings

These are the host's, for every player's agents: how far agents see and keep terrain loaded, and whether creative turns can be undone. The world's tool queue and loaded-area limits are shared by all players.

## Ownership

Bodies, stations, project blocks, wards and screens belong to whoever placed them.

- Body: a guest's body is tagged with its owner's player id. The host's are untagged, so they stay the host's whatever account opens the world.
- A body whose owner is offline stays in the world, frozen, and comes back to life when they rejoin. It is never offered for removal as unowned.
- Station: everyone sees the block, name, area, color and occupant. Settings, instructions, project link and spawning are the placer's alone, not the host's or an op's, since its project lives in the placer's BB. The index records who placed each station; none recorded means the host. While a guest is away, their stations keep the project and color they last had.
- Project block: configured by its placer alone, like a station.
- Breaking a station, project block or ward: its placer, the host (it's their world, and a guest may never return), or an op.
- Project block and rod: a project reference resolves only against the BB of whoever uses it. Dipping a rod resolves the block's project in the dipper's BB.
- World project: one per player, in that player's BB, keyed by the world's id.
- Ward: applies to every agent, whoever owns it. Placer, host or op configures it.
- Screen: its page exists only on the owner's client. Its address, who opened it and its threads are never sent to anyone; a guest's are kept under `joined/<world id>` on its own computer. Everyone else sees a blank, inert panel with its name, and the name of the agent holding its lease.
- Screen: only its owner places, names, navigates and powers it off, and only the owner's agents use it. The host keeps where it is, its name and its lease; a guest's agents' calls are resolved and leased on the host and carried out on the guest's client. A screen links only to a station of the same owner.
- Breaking a screen: its owner, the host or an op, as for a station.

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
- Packaging for a dedicated server.
- World-owned or always-on agents, and anything for public servers. A separate project.

## Testing

- Manual, in test clients: two players in one world, see the `minecraft-dev` skill.
- No evals for this push. They test models as world agents, not this.
- Game agents for testing can run on Haiku.
- `tools/lag` puts a delay between two test clients.
- Each test client has its own plugin in the one BB, which stands in for a separate BB. The real two-computer, two-account check is the user's, at the end.
- Measure scripts over a slowed link early: per-call latency and large payloads are the likeliest design risks.
