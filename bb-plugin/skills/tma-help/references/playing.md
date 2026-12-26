# Playing with agents

## Getting a body into the world

- Press **G** and choose **This world** under **New agent in**. If a chat is open, use **+ Agent**. Choose a provider and model, type a task and press Enter. The agent appears nearby. Selecting a coding project or **No project** makes a project agent instead.
- To choose the spot, hold the **Agent key** (Left Alt, Option on Mac) and right-click a block. Right-click the ghost and send its first message. The Spawn Bow and Soul Bow also place ghosts. A bow linked to a project summons project agents. Check **Agents → Bow presets** for model choices.
- Missing a kind of agent? Look for **Enable spawning** under **World agents** or **Project agents**. Missing a mob? Check **Agents → Default mobs**, **Choose mobs by provider** and **Choose only these mobs**. Modded mobs can work. A large body needs room to fit.
- If a fox can edit files but can't mine, leave the original agent and its conversation intact. Spawn another fox in **This world** for physical tasks. Both foxes will appear in Minecraft.

## Talking and interrupting

Right-click your agent to chat. Sneak and right-click for a world agent's inventory or a project agent's message box. Hold the Agent key and scroll to select a face. A question mark means an agent wants attention. Open its chat to see whether it's finished, blocked or asking for approval. A dim line in the chat that isn't the agent's work is a note the game sent the agent, such as that it is being attacked or that its script ended, which can start a turn; click it to read all of it.

Hold **Z** while looking at the agent and release to speak. Otherwise it can pick a nearby agent. To speak to several, keep holding **Z** and look at each of them. In chat, type `@Hazel @Ivy` before the message to send it to both. If typing works but voice fails, check the microphone and **Overview → Speech settings → Open in BB…**. In multiplayer, see [who hears what](workspaces.md#playing-with-friends).

**Steer** sends a correction during work. **Queue** waits for the turn to finish. Set **Interface → Messages to a working agent** to change the default. Speech and @mentions steer. **Stop** interrupts work but leaves completed actions in place. Private replies shown in game chat can be hidden under **Interface → Replies in chat**.

## Why a world agent can or can't act

Check **Game mode** on the agent. **World agents → Game mode** sets the default. **Match world** follows the world's mode and can select Creative + commands with cheats on. The player's own mode limits their agents unless the player is an operator. Agents can't raise their own mode.

- **Adventure** restricts breaking and placing to what the items allow.
- **Survival** uses inventory, tools, hunger and health. **Survival (invulnerable)** removes hunger and damage. Check reach, visibility, tools and materials before blaming pathfinding. **Prevent x-ray** hides unseen underground blocks and what is among them, except players, agents and creatures within 16 blocks. Monsters can target mortal agents.
- **Creative** can build without gathering materials. **Creative + commands** also uses the player's command permissions.
- **Gamemaster** can install data packs in this world and use KubeJS if installed. Only the player hosting the world in their own game with cheats enabled can grant this to their agents. Guests and dedicated server operators stop at Creative + commands. New KubeJS blocks or items may need matching scripts and assets on every client and a restart.
- World agents in any mode can apply resource packs. They change the owner's game across worlds until disabled. Other players won't see them and the agent camera won't show them.

**Undo** in the agent's chat reverses recorded block edits from its last Creative or higher turn, and each further click the turn before that, back through its last 100,000 block edits. Confirm the block count before using it. It's kept only until you leave the world. Check **Undo creative agents' turns** if absent. It doesn't roll back the whole world, files, or later effects like water spreading.

A **Guardian Ward** blocks agents' edits inside its area, including Creative edits, though they can still walk through its doors and gates. Right-click the ward and use **Show area** to check the boundary. Players can still build there. Don't disable a ward to get around a refusal.

A world agent's idle behavior (stand, wander or follow) pauses while it acts. An idle script can run between turns without a model call. After Stop it runs on but doesn't wake the agent until you talk to it. Press Stop again to turn it off. **Keep going mode** wakes a world agent when it stops, until it says it's done, using the player's plan. Each world agent has its own: set it in the composer while creating it or in the composer over the world, or click the row under the project in its chat. New world agents start with it off unless "Keep going mode on by default" is on in Mod settings. An agent can instead leave an idle script to carry on and wake it later.

**Agent reflexes** in **Mod settings → World agents** is on by default. While no script of theirs is doing something, Survival and Adventure agents' characters then flee from or fight creatures after them and swim up in deep water, and a hit from a creature stops what a script is doing. Each agent chooses for itself whether to flee, fight or do nothing, and whether to swim up. Turn it off to leave all of that to the agents. It's each player's own setting, for their own agents in any world, and their agents are told when it changes. Either way, agents are told when their character is hurt or hungry.
