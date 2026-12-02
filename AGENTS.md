## Targets

One source tree builds the mod for Minecraft 1.21.1 and 26.3, both on NeoForge, under one release number, and both are maintained. 26.3 is the primary target: `src/` is committed as written for it, and new test clients default to it.

- `settings.gradle.kts` lists the targets. Stonecutter gives each one a project in `versions/<version>`, built by `build.gradle.kts`. `stonecutter.properties.toml` holds each target's NeoForge and Java versions and its Minecraft and NeoForge ranges for `neoforge.mods.toml`.
- The bundled BB runtime and plugin are the same for every target: the root project (`stonecutter.gradle.kts`) builds them once into `build/` and every target's JAR packs that output. A target's JAR is `versions/<version>/build/libs/too-many-agents-<release>+<version>.jar`; the mod's own version stays the plain release from `bb-plugin/package.json`.
- Where Minecraft's or NeoForge's API differs, mark only the differing lines with a Stonecutter condition at the version that changed it, such as `//? if >=26.1 {` (or `>=26.3` when not looked up), with the 1.21.1 code in the commented-out branch. Keep each condition as small as the difference, and prefer a form both versions compile when there is one. 1.21.1's behaviour must not change, and 26.3's must equal it.
- Names that changed one for one are `replacements` in `stonecutter.gradle.kts`, so sources carry no condition for them. They apply to Java sources only, both ways, so a new one must not match anything else in `src/`.
- The access transformer is processed like the sources: each target reads its own copy from `versions/<target>/build/generated/`, so its entries take `#? if` conditions.
- Building another target processes its own copy of the sources under `versions/<target>/build/`, so there is no need to switch. To edit as another target, run `tools/build "Set active project to 1.21.1"`, and `tools/build "Reset active project"` before committing.

## Development

- Start from the player's experience and one working end-to-end slice. One source tree, one mod JAR per Minecraft version, ordinary Java; a new interface, layer, library or module needs a concrete simplification to justify it.
- Build with `tools/build` (every target), `tools/build :26.3:build` (one target) or `tools/build :26.3:compileJava` (compile only). Gradle runs on Java 25 and downloads it, and each target's toolchain (21 for 1.21.1, 25 for 26.3), when missing.
- When a Minecraft API is uncertain, read the generated sources: `versions/<target>/build/moddev/artifacts/*-sources.jar`, after `tools/build :<target>:createMinecraftArtifacts`.
- Code is the source of truth. Don't write feature inventories, implementation summaries or milestone reports unless asked.
- Write Minecraft UI hints and errors as plain sentences, such as "Showing areas, press Esc to hide": no " - " separators, semicolons or decorative glyphs. Where a list or label needs a separator, use a single hyphen, never middle dots or bullets.

## Verifying changes

Compiling proves nothing about runtime. Verify what you changed by doing it in a test client on the target it affects: use the `minecraft-dev` skill. A test client keeps the Minecraft version of its first game, since another version would upgrade its worlds for good. There is no unit test suite, and don't write unit tests after implementing. `tools/eval` is not a test: it measures agents on tasks, and runs only when the user asks for a run. Report what you actually exercised and what you couldn't.

`tools/conformance/run` (see its README) is not a test suite to run after a change, and it is very slow: never run it by default or to make sure nothing broke. It answers one question, whether the scripting API and the agent tools do the same thing in the world on both targets. It is made of areas, one file each in `tools/conformance/cases/` (`blocks`, `containers`, `movement`, `tools` and so on), and every case in an area runs on its own. For a change that could alter what the API or a tool does, run only the area that covers it (`tools/conformance/run --client conf1 blocks`) or the one case (`'blocks/dig breaks a block and reports the update'`), on each target, with `--compare 1.21.1 26.3` to show where the versions disagree. A new API member or tool option needs a case of its own: add it to the area it belongs to, or start a new area when none fits, and run just that. Run every area only when the user asks. For anything else, such as UI, tooling, the build, BB or packaging, it shows nothing: do the changed thing in a test client instead.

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
