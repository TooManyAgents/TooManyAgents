# Connections and saves

## Can't start or connect

1. Check the Minecraft version against the mod JAR and NeoForge installation. Use one matching JAR in the instance's `mods/` folder and restart after replacing it. The mod bundles BB and Node for macOS (Apple silicon or Intel), Windows x64 and Linux x64.
2. Open **Mod settings → Overview**. **G** takes you there while BB is starting. The first launch extracts the runtime and installs its plugin. Wait for the status, then use **Try again** if offered. If it still fails, ask for the exact status or error without credentials.
3. If versions conflict, close other Minecraft instances using this mod and check their mod versions. They share one BB per computer user. A newer mod can replace an older plugin once other games disconnect. **Use this mod's plugin** can replace a newer plugin. Prefer updating the older mod, especially if a newer BB already opened the data.
4. If BB connects but the provider is missing, check that the provider's own CLI is installed and signed in under the same computer account. Use **Open BB…** to check the provider and available models in the mod's BB. Don't install a second BB or point the player at a separately installed BB's conversations.

**Keep BB running** keeps work reachable in BB after Minecraft exits. Otherwise BB normally stops about 30 seconds after the last game closes. Physical actions still require the world to be open.

## Agent appears but does nothing

- A spawn ghost is waiting for its first message. Right-click it and send a task.
- Open the chat for a pending approval, question, queued message, provider error or usage limit. A held first turn may be waiting for concurrency. Check `bb concurrency-limit status` before proposing a change. Don't spawn duplicates.
- If a body can chat but can't build, check **This world**, game mode, materials and wards in [Playing with agents](playing.md). If disconnected, check the original world, player, BB and conversation. Reconnecting doesn't recreate deleted threads.
- For a missing agent, check **Mod settings → Agents → Restore archived agents**. Archiving stores the body with its inventory and frees its station. The world limits how many archived bodies it keeps. If the old body was forgotten, restoring can give it a fresh body without its old inventory. Don't delete a conversation to fix a connection.

## Moved or copied a world

The world save holds bodies, inventories and placed blocks. Each player's computer holds local links and screen contents under `~/.too-many-agents/worlds/<world-id>/`. BB holds conversations, approvals and queues in `~/.too-many-agents/bb-data/`. A world backup alone doesn't include these or the project files.

World agents normally share `~/.too-many-agents/workspaces/<world-id>/` including scripts, builds and `memory.md`. Find it under **World agents → World workspace → Open folder**. Check whether the agent selected **Own folder**. Coding projects keep their own folders.

Only the host resolves a changed save location. Explain the consequences before the player chooses.

- **Moved original** retains the world identity and reconnects existing local history.
- **Separate copy** starts a new identity with a fresh workspace and blank screens. Inherited bodies and their inventories are removed from the copy. Stations and project blocks need their local projects reconnected. The original stays separate.

If the location record is unreadable, preserve the save and local data and look for a backup before choosing. Never suggest clearing the mod folder, deleting frozen bodies or replacing a world as a routine reset.
