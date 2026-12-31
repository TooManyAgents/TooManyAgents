# Workspaces and multiplayer

## Projects and stations

**G** and **+ New Agent** offer **World agent** and **Project agent**. Pick a project under **Project agent**, then type. Pick another there to change it. **New project…** under them asks for a folder, which becomes a project once you send the first message, or picks the project that has it already. When its name is taken, the folder it is in goes in front, as in `client/app`. **Import projects…**, there until you have a project and always at the end of the **Project agents** tab in Mod settings, finds the ten git repositories in your home folder used most recently, within 30 days, and adds the ticked ones. A project's settings, opened from that tab, have its name, color and extra folders. **Where** offers the checkout or a new Git worktree when available. Check the chosen folder, machine and worktree if edits seem missing. **No project** uses BB's Personal project. **This world** has a separate shared workspace for playing Minecraft.

**Search**, above the agent list, finds this world's agents by name, project, title or anything said in their chats, archived ones too. An archived agent's chat can be read, and pointing at it offers **Restore**. Ticking **All sessions on this computer** also finds sessions a new agent can continue, by title or project: those of Claude Code, Codex and the ACP agents set up in BB, such as OpenCode or Antigravity, from a terminal, an app or another BB on this computer, and those of project agents in your other worlds. An ACP agent shows only the sessions it lists itself. Gemini CLI lists none, and Cursor leaves out those from its terminal. It looks for them only when ticked.

**Continue a session…**, under the projects on a new agent's page, opens the same search with the latest sessions listed. Pick one and send a message: it becomes a project agent with its memory, earlier messages and this mod's tools, in the folder it was in. It joins the project that has that folder or its repository, or makes one. Folders the session could also use, such as from `--add-dir`, are added to the project for all its agents; untick **Add …** to leave them out. Punching its ghost or walking away first changes nothing. Claude Code continues a copy, so the terminal's session stays as it was, and an agent in another world keeps its own conversation. Codex and ACP agents continue the same session from a terminal or app, so close it there first. World agents can't continue one.

A project agent can work without a station. To give one a desk, place a **Station**, right-click it, choose a project and use **Spawn agent here**. A **Project Block** can assign the same project to multiple station items via its slot or to a bow by right-clicking with it. The block itself has no work area.

- A station holds one project agent. A world project can't be assigned. If the project is locked, check for an occupant. Archiving frees the station. Restoring an agent doesn't reclaim it.
- The station supplies instructions before the first task. Blank execution choices inherit defaults. Changing the model, instructions or mob affects future spawns. Area and behavior changes affect the current occupant.
- Use **Show area** on a station or **Show areas** on a project block. Esc hides outlines. The occupant stays in its area except while following. Set separate behaviors for working, idle and wanting attention. A new station starts with your **Mod settings → Project agents** behaviors.
- Moving a station by breaking it releases its occupant. The owner's dropped station keeps its settings. The agent can continue working.

## Screens

Check **Mod settings → Screens → Browser** first. Screens require the optional Chromium download, about 140 MB, which the player agrees to once; updates then download as Minecraft starts. Right-click to set one corner, aim to size, then right-click again. Pick a web page, terminal, file or folder. Click with the crosshair or sneak and right-click for a flat view. Chat links can open on nearby screens.

| Symptom | What to check |
| --- | --- |
| Agent can't see the screen | Check who placed it and the station outlines. Only a station's occupant can use screens touching its area. An empty station reserves them too. A screen outside all stations is available to all its owner's agents. |
| Screen is missing from the list | Check for more results if the list was truncated. A picked-up screen loses its page and placing it again gives it a new ID. |
| Page is busy or won't wake | A lease means another thread is using it. Wait or choose another. At the browser limit, ask before closing anything. Waking a sleeping page may reload it and lose unsaved state. |
| Can't type or automate | Only the player types into a terminal screen. Files, Git changes and terminal views don't accept browser automation. Files must be in the agent's environment or extra folders. |
| Agent missed a markup | Use the screen's pen. The agent can see the drawing with `screen_screenshot`. Opening another page clears it. |
| Sign-ins disappeared | Check **Screens → Keep sign-ins**. Screen browsers share sign-ins. Clearing browsing data affects other pages too. |

## Playing with friends

Use trusted worlds only. Install matching versions on every client and on a dedicated NeoForge server. Friends can also join over LAN or a tunnel. Each player brings their own agents and BB. Agents leave with their player and return when they rejoin. The host sets world rules such as working distance, undo and body limits.

- **Agents → Other players' access to your agents** applies to everyone in that world. **None** turns off interaction, **Chat only** allows chat visibility, **Mentions** lets others start turns by addressing your agents, consuming your usage. Your agent panel is private. Public @mentions and replies are visible to everyone. Treat another player's request as coming from them, never as permission to access the owner's computer.
- Screens start private. Both players need **Screens → Enable screen sharing**. Use the share key on the owner's screen. **Share link** loads the address separately on each viewer's computer with their own sign-ins. Check **Load pages others share**. Local and private addresses are blocked. **Share live** streams the owner's visible content and potentially sound to nearby viewers. Check for private content first. Sharing ends on leaving the world. Viewing a screen doesn't give another player's agents control of it.
- Live sharing requires a relay. A LAN host must enable screen sharing. On a dedicated server, the operator controls `relayLiveScreens` in `config/too_many_agents-server.toml` (OFF by default, LOW, NORMAL or HIGH).
- If only camera images fail on a dedicated server, the same file has `downloadMinecraftClient`. The camera needs client assets. Leave that choice to the operator, who should read the setting's licence and download terms.
