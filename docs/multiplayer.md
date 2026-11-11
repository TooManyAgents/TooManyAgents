# Multiplayer push

Working notes for the `multiplayer` branch. Delete when the work lands.

## What we're building

- Friends in a trusted world: plain Open to LAN, or any tunnel the players choose (Tailscale, Essential, e4mc). We build no tunnel. Not for public servers.
- Every player brings their own agents from their own BB. Agents only ever come from an owner's side.
- Singleplayer stays exactly as it is, or better.

## Shape

- Two halves. The owner's half is the BB link, agent records and UI, on the owner's computer. The world's half is bodies, actions and world records, on whoever runs the world.
- The halves talk over game packets, for the host as well as guests. No host shortcut, so a dedicated server stays possible later.
- The owner's half must not depend on UI.
- The server trusts nothing a client claims: every request is checked against the sending player.

## Ownership

Bodies, stations, project blocks, wards and screens belong to whoever placed them.

- Station: everyone sees the block, name, area, color and occupant. Settings, instructions, project link and spawning are the owner's.
- Project block and rod: a project reference resolves only against the BB of whoever uses it.
- World project: one per player, in that player's BB, keyed by the world's id.
- Ward: applies to every agent, whoever owns it. Placer or op configures it.
- Screen: its page exists only on the owner's client and its address is not sent to others. A screen links to a station of the same owner.
- A body is present only while its owner is connected.

## Who an agent listens to

Set by the owner on their own client, per player: none, talk, or direct. Default is the owner only. No filtering of signs or books.

Always owner-only: the agent's panel and history, approvals and questions, the body's inventory.

## Left out

- Watching each other's screens. Wanted, later.
- Packaging for a dedicated server.
- World-owned or always-on agents, and anything for public servers. A separate project.

## Testing

- Manual, in test clients: two players in one world, see the `minecraft-dev` skill.
- No evals for this push. They test models as world agents, not this.
- Game agents for testing can run on Haiku.
- Each test client stands in for a separate BB. The real two-computer, two-account check is the user's, at the end.
- Measure scripts over a slowed link early: per-call latency and large payloads are the likeliest design risks.
