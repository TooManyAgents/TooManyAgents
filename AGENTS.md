## Development

- Start from the player's experience and one working end-to-end slice. One Gradle module, one mod JAR per platform, ordinary Java; a new interface, layer, library or module needs a concrete simplification to justify it.
- Build with `tools/build` (Java 21). When a Minecraft API is uncertain, read its locally generated sources.
- Code is the source of truth. Don't write feature inventories, implementation summaries or milestone reports unless asked.
- Write Minecraft UI hints and errors as plain sentences, such as "Showing areas, press Esc to hide": no " - " separators, semicolons or decorative glyphs. Where a list or label needs a separator, use a single hyphen, never middle dots or bullets.

## Verifying changes

Compiling proves nothing about runtime. Verify what you changed by doing it in a test client: use the `minecraft-dev` skill. There is no test suite to run, and don't write unit tests after implementing. `tools/eval` is not a test: it measures agents on tasks, and runs only when the user asks for a run. Report what you actually exercised and what you couldn't.

Test game agents run Claude Code on Sonnet 5.5 at medium effort: `spawn --provider claude-code --model claude-sonnet-5-5 --effort medium`.

`tools/dev start|reload` run outside the sandbox (they open a window) and return once the game is ready or has failed: run each on its own, never inside your own wait loop, and put a bound on any other wait.

## Boundaries

- BB owns conversations, providers, approvals, queues, projects and worktrees. Java owns game objects, world records and execution safeguards. Agent instructions and coordination tools live in `bb-plugin/`; `bb-plugin/surface/tools.json` holds the physical tool schemas shared by the plugin and Java.
- The mod brings its own BB: `bb-runtime/` pins it, each JAR carries one platform's runtime, and only `BbServer` and `bb-runtime/supervisor.ts` start or stop it, in the player's `~/.too-many-agents`. A BB the user installed themselves may be serving unrelated work: never use, start, stop, upgrade or change it, and never call the `bb` on PATH. Test clients share a BB per checkout in `run/dev/bb`, reached with `tools/bb`.
- Game objects stay on their owning thread. HTTP works on serialized snapshots and schedules bounded actions; it never reads the live world.
- Every queued world action names its world session and expires if not started. Physical callbacks come from the agent's own BB thread. Never automatically retry an action whose outcome is unknown.
- Bind to loopback. Keep the connection descriptor and token out of source control and output.
- Install only our own JAR and scripts. Never touch the user's worlds, launcher configuration or other mods, and never commit game sources or JARs. The exceptions are a pack a Gamemaster agent applies, which is written into the open world's `datapacks/` (and, with KubeJS installed, its scripts into KubeJS's folders), and a resource pack any agent applies, which is written into its own player's game's `resourcepacks/`.
- Scope is singleplayer, or a trusted world friends join over LAN, a tunnel or a dedicated server. Every player's agents come from their own client and BB; the host's world side serves guests over `Link`. A dedicated server is only that host: no agents, BB or browser of its own. No world-owned agents, nothing for public servers.
