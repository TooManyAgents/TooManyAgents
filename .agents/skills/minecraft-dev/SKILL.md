---
name: minecraft-dev
description: Run, reload and drive Too Many Agents in a test Minecraft client to see a change working - native UI, agent panels, POV, physical actions, real agent turns. Use whenever a change needs verifying at runtime or the user asks to run or test the mod.
---

# Testing in Minecraft

The mod has its own test clients and in-game controls, so you can exercise almost anything yourself without desktop automation or asking the user to click.

Test the change you made, the way a player would meet it. Pick the few interactions that would show it working or broken, do them, look at the result. Don't sweep unrelated features.

## Clients

- `tools/dev start alpha` creates or reopens a guarded test world in `run/clients/alpha/`. Each named client has its own plugin, browser profile and logs; use a separate client per concurrent driver. A checkout's test clients share one BB in `run/dev/bb/`, whatever their Minecraft version: the first client starts it, it stops after the last, and `tools/bb` is its CLI (`tools/bb thread list`).
- A client plays one Minecraft version, fixed by its first game: `tools/dev start alpha --target 26.3` makes a 26.3 client, and the default is the primary target (`tools/dev targets`). Asking an existing client for another version is refused, since that version would upgrade its worlds for good; use another client id. Clients on different versions can run at the same time.
- `tools/dev reload alpha` after edits (or Reload changes in the Escape menu). It builds the client's target first, reloads only the plugin for plugin changes, and saves/restarts Minecraft for Java, resource or `bb-plugin/surface/tools.json` changes. `tools/dev reload alpha --plugin` builds and installs only the plugin, without compiling Java, into the running game: for when the Java doesn't build. It is refused if `tools.json` changed.
- `tools/dev stop alpha` saves and stops. Stop only the dev JVM you identified.
- `tools/dev` with no arguments is the user's personal game in `run/play/`. Never use it or its worlds for testing.

## Driving the game

Always target a client explicitly: `tools/game --client alpha ...`. `tools/game --help` lists commands; `ClientControls.java` has the `ui` arguments.

- `state` - snapshot of the game, agents and screens.
- `ui widgets` - native widget bounds of the open screen. `ui screenshot` - the real framebuffer; look at it.
- `ui click|hover|text|key|scroll --json '{...}'` - real screen event handlers, in the open screen's coordinates. `ui hover` moves Minecraft's own cursor, so tooltips show in screenshots.
- `ui list` (inventory with agent panels), `ui inventory --agent ID`, `ui vanilla_chat`, `ui mod_settings`, `ui bb_setup` open those views. Setup and lifecycle UI work at the dev title screen without a world.
- Agents: `spawn`, `send`, `transcript`, `tool` drive real turns and physical tools; confirm their effects with independent observations of the world, not the agent's own report.
- `dev native-checks` spawns a native interaction fixture body that some `dev` operations need.

Development-world controls (require the dev flag and the guarded world):

- `ui dev_pause`, `ui dev_resume`, `ui dev_leave` - vanilla pause and save-and-disconnect.
- `ui dev_gui_scale --json '{"scale":3}'` - layout at another GUI scale.
- `ui dev_key --json '{"key":71}'` - Minecraft's own keyboard handler, for keybinds.
- `ui dev_switch_world` toggles between the guarded world and the flat `too-many-agents-development-other`; `ui dev_open_world --json '{"name":"too-many-agents-development"}'` opens either from the title screen; `"plain":true` makes a world that doesn't exist yet survival with cheats off. Use these for persistence and world-isolation. `"name":"too-many-agents-survival"` is an ordinary survival world (normal terrain, structures, Normal difficulty, cheats on; optional `seed`), for watching agents play.

## Two players in one world

Each test client is its own player, named after the client. To put `beta` in `alpha`'s world:

- `tools/game --client alpha ui dev_open_lan --json '{"port":25599}'` opens alpha's development world to this computer only, without account checks.
- `tools/game --client beta ui dev_leave`, then `ui dev_join --json '{"port":25599}'` from the title screen. `ui dev_disconnect` returns beta to the title screen. `ui dev_respawn` respawns a dead test player.
- Drive and observe each side with its own `--client`. Alpha's `command "tp beta alpha"` brings the guest over.

## Dedicated server

`tools/dev server start|stop|reload|status` runs this checkout's packaged JAR on a dedicated NeoForge server in `run/servers/<target>/`, headless, on `127.0.0.1:25598`. Each Minecraft version has its own directory and world; `--target 26.3` picks one, and the default is the last started server's target. One server runs at a time: `reload --target` switches, stopping the other. Start returns once the server is ready or has failed; its output is in `run/dev/server/server.log`, crash reports in `run/servers/<target>/crash-reports/`.

- First start writes an offline, flat test world with command blocks, no spawn protection and RCON on `127.0.0.1:25597`. Its password stays in `run/servers/<target>/server.properties`; never print it. Later starts keep edits there; delete that directory for a fresh world.
- `tools/dev server command "op alpha"` runs any Minecraft command over RCON and prints the reply. Use it for `op`, `gamemode`, `tp`, `kill`, `execute if ...`; `tools/game command` only reaches a client's own hosted world.
- Clients join from the title screen: `tools/game --client alpha ui dev_leave`, then `ui dev_join --json '{"port":25598}'`. A joined client's `tools/game state` has `guest`, the `address` it joined and the `host` player, blank on a dedicated server.
- The server's world is named as the development world, so joined clients keep the `ui dev_*` controls (keys, mouse, look, press). Server-side work like `item replace` and `tp` goes through `tools/dev server command`.
- The camera is off until `downloadMinecraftClient = true` in `run/servers/<target>/config/too_many_agents-server.toml`; the mod then downloads the Minecraft client into `run/servers/<target>/too-many-agents/`. The setting reloads live.
- `tools/dev server reload` builds, and restarts the server only if the build changed. Reload clients separately.
- Only one checkout can run the server at a time, since the ports are fixed.

## Previewing without an agent

`tools/fixtures/chat.py --client alpha` opens a fixture conversation in the real agent view (dimmed workspace, sidebar, details, composer). It covers every timeline row and work kind, a finished and a live turn, every approval kind, questions and forms, queued messages, mentions, attachments, and the Markdown in `tools/fixtures/chat/reply.md`. Use it to check chat rendering or restyle it without running an agent; then `ui screenshot`.

- `--modern-font` / `--no-modern-font` sets the chat font setting first.
- `--expanded` opens every row's body.
- Images and pages resolve by file name from `tools/fixtures/chat/`, whatever path the Markdown uses; a missing file shows the image failure state. Mermaid renders through the plugin. Approvals, questions and queued messages (steer, edit, delete) act on the preview's own state; BB links show what they would open. At the top of the transcript, Reset preview restores the fixture and Modern font toggles the chat font.
- Add a row or file there when the chat gains something new to show.

`tools/fixtures/files_view.py PARENT` builds a real git repository with staged, unstaged, branch and linked-worktree changes, hostile git config and unsafe preview files. It prints paths and expected changes as JSON. A `HELPER-RAN` marker file appears if anything runs its git helpers.

## Packaged builds

Managed clients run frozen packaged JARs. When packaging matters, confirm the artifact and staged JAR hashes match, the mod is listed once, and the classpath has no project classes. To test ordinary (non-managed) setup: stop the managed `test` client, run `tools/build :1.21.1:build`, then separately `tools/build :1.21.1:runPackagedClient -PpackagedJarRun -PdevWorld`. It plays in `run/`, the `test` client's directory, so it is refused on another version than that client's.

## Rules

- Tokens are read privately from the game's connection descriptor. Never print them.
- Never use the user's game, worlds or BB instance as fixtures.

## Gotchas

- Client log stops at `Backend library: LWJGL` and `connection.json` never appears: the shell can't open a window (seen under Claude Code's macOS sandbox). Launch outside the sandbox. Access-transformer changes regenerate Minecraft artifacts in the system temp directory and can fail the same way.
