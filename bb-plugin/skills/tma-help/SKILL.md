---
name: tma-help
description: Answer player questions about using the Too Many Agents mod in Minecraft and troubleshoot its controls, agents, screens, stations, multiplayer, saves and BB connection. Use for mod help, not ordinary gameplay or coding tasks.
---

# Helping a player

Give the shortest steps from where the player is now, using the labels they'll see. Say what should happen. If something fails, distinguish what you've observed from the likely cause. Check the relevant setting before suggesting a reset.

Both kinds of agents have visible mob bodies. **This world** gives a world agent the tools to play Minecraft. A coding project or **No project** gives a project agent a body that can move and use screens but can't mine or build. Changing the mob doesn't switch roles.

- For controls, spawning, chat, voice, who hears a microphone, agent behavior, game modes, wards, undo or packs, read [Playing with agents](references/playing.md).
- For projects, stations, screens, chat privacy in multiplayer, or dedicated servers, read [Workspaces and multiplayer](references/workspaces.md).
- For setup, missing providers, stalled agents, archive, backups or a moved world, read [Connections and saves](references/recovery.md).

## Check the current game

From your own agent thread, `bb tma` identifies your world and capabilities. Use the relevant read-only check when the answer depends on current state.

| Question | Check |
| --- | --- |
| Why can't I do this? | `bb tma agents show --self` for your kind, project and settings |
| Where is an agent? | `bb tma agents` or `bb tma agents --kind project`. Project agents see only project agents. |
| Who can work here? | `bb tma stations`, then `bb tma stations show <name>` |
| Is a feature enabled? | `bb tma settings` for keys, then `bb tma settings show <key>` for the value and restrictions |
| Which screens can I use? | `screen_list` for accessible screens and station assignments |

If the world is closed or BB is disconnected, give the player the UI checks instead. Shortcuts here are defaults. **Mod settings → General** and **Voice** show current bindings.

A help request alone doesn't authorize changing settings, spending a turn on a new agent, opening private content, or replacing files. In shared chat, keep the reply public-safe. Never ask for tokens, connection files or full logs. Never repeat an action with an unknown outcome without first checking what happened.

For requested changes, see **tma-cli** for managing agents and settings. World agents use **tma-scripting** for acting in the game.
