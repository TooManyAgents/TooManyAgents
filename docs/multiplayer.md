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

## Not hardened

This is for trusted worlds. The host checks that a request names the sender's own body, but:

- Restoring a stored body spawns the entity data the guest's client sends.
- Requests that name only an agent id (undo, releasing a station) aren't checked against an owner.
- A body that isn't loaded is checked against what the other owners publish, not against the body itself.
- One guest can hold a lot of the host's memory with unfinished messages (64 of 32 MiB).

## Known gaps

- A body destroyed while its owner is offline isn't reported when they return; the record corrects itself when the body is next checked.
- A guest whose spawn reply is lost leaves a body its records don't know, which is then offered for removal.
- The settings screen doesn't rebuild its listening rows when a player joins or leaves while it is open.
- A guest's refusal on the host's ward says "The host's ward", not the host's name.

## Ownership

Bodies, stations, project blocks, wards and screens belong to whoever placed them.

- Body: a guest's body is tagged with its owner's player id. The host's are untagged, so they stay the host's whatever account opens the world.
- A body whose owner is offline stays in the world, frozen, and comes back to life when they rejoin. It is never offered for removal as unowned.
- Station: everyone sees the block, name, area, color and occupant. Settings, instructions, project link and spawning are the owner's. The index records who placed each station; none recorded means the host.
- Project block and rod: a project reference resolves only against the BB of whoever uses it.
- World project: one per player, in that player's BB, keyed by the world's id.
- Ward: applies to every agent, whoever owns it. Placer or op configures it.
- Screen: its page exists only on the owner's client and its address is not sent to others. A screen links to a station of the same owner.

## Who an agent listens to

Set by the owner on their own client, per player: none, talk, or direct. Default is the owner only. No filtering of signs or books.

- none: their chat never reaches your agents, and they don't see your agents' speech bubbles. They still see the card and whose agent it is.
- talk: your agents hear them, and they see the speech bubbles.
- direct: they can also address one of your agents by name, which arrives in its conversation marked as theirs.

The host applies the levels, from what each owner publishes.

Always owner-only: the agent's panel and history, approvals and questions, the body's inventory.

## Left out

- A guest's own screens. Screens work for the host only; a guest sees the host's as blank panels and can't place one. The page address still reaches guests in the entity's synced data.

- Watching each other's screens. Wanted, later.
- Packaging for a dedicated server.
- World-owned or always-on agents, and anything for public servers. A separate project.

## Testing

- Manual, in test clients: two players in one world, see the `minecraft-dev` skill.
- No evals for this push. They test models as world agents, not this.
- Game agents for testing can run on Haiku.
- `tools/lag` puts a delay between two test clients.
- Each test client has its own plugin in the one BB, which stands in for a separate BB. The real two-computer, two-account check is the user's, at the end.
- Measure scripts over a slowed link early: per-call latency and large payloads are the likeliest design risks.
