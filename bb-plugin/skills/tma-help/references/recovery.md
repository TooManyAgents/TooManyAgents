# Connections and saves

## Can't start or connect

1. Check the Minecraft version against the mod JAR and NeoForge installation. Use one matching JAR in the instance's `mods/` folder and restart after replacing it. Agents run on macOS (Apple silicon or Intel), Windows x64 and Linux x64.
2. The title screen asks to install Node.js and BB (about 110 MB) each launch until the player agrees. **Continue to menu** lets setup run while playing. After skipping, press **G** in a world to start setup or check progress. Minecraft instances share the install in `~/.too-many-agents/components`. Agreeing once covers required updates at startup. The player can keep playing during setup. If offered, choose **Try again**. Check whether the network blocks nodejs.org or registry.npmjs.org. npm's log is `~/.too-many-agents/components/npm-install.log`. If it still fails, ask for the exact error without credentials.
3. Choose **Update now** at the title screen or open **Updates** in mod settings. Once the update is ready, quit Minecraft and reopen it from your launcher. **Ignore** skips this launch. A launcher update works too. **Update required** means a newer Too Many Agents has run on this computer. Use the same mod release in each instance, with the right JAR for each Minecraft version. Multiplayer players using the mod must match their host.
   If the update fails, close other games using the same folder and try again. If the launcher stops the installer, update through the launcher. Keep only one Too Many Agents JAR in `mods/`. The last backup and `helper.log` are in the instance's `too-many-agents/update/`. Never restore a backup over a newer running game.
4. If BB connects but the provider is missing, check that the provider's own CLI is installed and signed in under the same computer account. Use **Open BB…** to check the provider and available models in the mod's BB. Don't install a second BB or point the player at a separately installed BB's conversations.

**Keep BB running** keeps work reachable in BB after Minecraft exits. Otherwise BB normally stops about 30 seconds after the last game closes. Physical actions still require the world to be open.

## Agent appears but does nothing

- A spawn ghost is waiting for its first message. Right-click it and send a task, or mention it in chat.
- Open the chat for a pending approval, question, queued message, provider error or usage limit. A held first turn may be waiting for concurrency. Check `bb concurrency-limit status` before proposing a change. Don't spawn duplicates.
- If a body can chat but can't build, check that it is a world agent, its game mode, materials and wards in [Playing with agents](playing.md). If disconnected, check the original world, player, BB and conversation. Reconnecting doesn't recreate deleted threads.
- For a missing agent, look for it with **Search** above the agent list, or in **Mod settings → Agents → Restore archived agents**. Archiving stores the body and frees its station. What the agent was carrying drops on the ground where it stood. The world limits how many archived bodies it keeps. If the old body was forgotten, restoring gives it a fresh body. Don't delete a conversation to fix a connection.

## Moved or copied a world

The world save holds bodies, inventories and placed blocks. Each player's computer holds local links and screen contents under `~/.too-many-agents/worlds/<world-id>/`. BB holds conversations, approvals and queues in `~/.too-many-agents/bb-data/`. A world backup alone doesn't include these or the project files.

World agents normally share `~/.too-many-agents/workspaces/<world-id>/` including scripts, builds and `memory.md`. Find it under **World agents → World workspace → Open folder**. Check whether the agent selected **Own folder**. Coding projects keep their own folders.

Only the host resolves a changed save location. Explain the consequences before the player chooses.

- **Moved original** retains the world identity and reconnects existing local history.
- **Separate copy** starts a new identity with a fresh workspace and blank screens. Inherited bodies and their inventories are removed from the copy. Stations and project blocks need their local projects reconnected. The original stays separate.

If the location record is unreadable, preserve the save and local data and look for a backup before choosing. Never suggest clearing the mod folder, deleting frozen bodies or replacing a world as a routine reset.
