![Too Many Agents](https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/wordmark.png)

<p align="center">
<a href="https://github.com/TooManyAgents/TooManyAgents/releases/latest"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/readme/badge-install.png" alt="Install" width="123" height="44"></a>&nbsp;&nbsp;
<a href="https://github.com/TooManyAgents/TooManyAgents/releases/latest"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/readme/badge-neoforge.png" alt="NeoForge 1.21.1, 26.3, 26.4" width="293" height="44"></a>&nbsp;&nbsp;
<a href="https://ko-fi.com/spudfield"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/readme/badge-support.png" alt="Support" width="141" height="44"></a>
</p>

This is a Minecraft mod that lets you spawn coding agents running on your computer (like Claude Code, Codex, and dozens more) as mobs that you control by talking to in the game. In addition to regular agents that hang out in the world while working on your projects, 'world agents' are the same agents given an inventory, the ability to see, and a tool to act as a player would through code.

This isn't designed to be used in any particular way and shouldn't be taken too seriously. You can use it as a model testbed, try to get work done while playing Minecraft, or whatever else you can think of. Its an experiment in interacting with agents inside a sandbox game.

**Setup is extremely easy**: just install the mod and be signed in to whichever providers' CLIs you want to use. It runs [bb](https://getbb.app) between the game and your agents (requires a download on first launch), and uses the official harnesses that you install separately, so your subscriptions work and are safe to use.

#### Controls

| Default   | What it does                                                                    |
| --------- | ------------------------------------------------------------------------------- |
| `Alt`/`⌥` | **Modifier key** for chat shortcuts + spawning, archiving, and selecting agents |
| `G`       | Open the **chat interface**. Also comes up when you right click an agent        |
| `Z`       | **Speak** (hold or tap)                                                         |

[Basics](#basics) / [Screens](#screens) / [Project agents](#project-agents) / [World agents](#world-agents) / [Multiplayer](#multiplayer) / [Customizing](#customizing)

<h6 id="basics"></h6>

<br>

<img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/readme/title-basics.png" alt="Basics" width="838">

<table><tr>
<td align="left" valign="top" width="33.3%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/spawnbow.webp" alt="Spawning an agent with a Spawn Bow" width="2000"><br>Use the modifier key or a Spawn Bow to spawn an agent. Right click to chat and 2x left click to archive while holding the key or a bow</td>
<td align="left" valign="top" width="33.3%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/mob-cycle.webp" alt="One agent cycling through mob bodies" width="2000"><br>Agents can be (almost) any vanilla or modded mob. The mod comes with a few and you can make your own with mods</td>
<td align="left" valign="top" width="33.3%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/voice.webp" alt="Speaking to two agents at once" width="2000"><br>You can also use speech to text with <code>Z</code> or @mention them in the chat. Addressing multiple at once works</td>
</tr></table>

<br>

<table><tr>
<td align="left" valign="top" width="100%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/interfacerecording.webp" alt="The chat interface" width="2000"><br>Full, familiar chat interface for when you need it. Has just about everything you'd expect and lots of shortcuts with the modifier key</td>
</tr></table>

<br><br><br>

<h6 id="screens"></h6>

<img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/readme/title-screens.png" alt="Screens" width="838">

<table><tr>
<td align="left" valign="top" width="50%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/screenplacement.webp" alt="Placing a screen" width="2000"><br>Screens are placeable browser tabs complete with spatial audio, terminals, file viewer, and live sharing in multiplayer</td>
<td align="left" valign="top" width="50%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/screenusewithagent.webp" alt="An agent using a screen" width="2000"><br>Agents can see and use screens. Of course you can too</td>
</tr></table>

<br><br><br>

<h6 id="project-agents"></h6>

<img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/readme/title-project-agents.png" alt="Project agents" width="838">

<table><tr>
<td align="left" valign="top" width="100%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/projectworkers.webp" alt="Project agents at work" width="2000"><br><b>Project agents</b> are just regular coding agents that work on your projects (one or more folders). They can spawn and talk to other agents</td>
</tr></table>

<br>

<table><tr>
<td align="left" valign="top" width="100%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/workingwithprojectagents.webp" alt="Working alongside project agents" width="2000"><br>They are deliberately not told about being in Minecraft so they can focus on work, but you can configure what they do (like wander, follow, etc) based on their working status</td>
</tr></table>

<br>

<table><tr>
<td align="left" valign="top" width="50%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/projectblock.webp" alt="Dipping a bow in a Project Block" width="2000"><br>Project blocks are markers you can dip bows in to set the default for agents you spawn with them</td>
<td align="left" valign="top" width="50%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/stationoutline.webp" alt="A station's outlined area" width="2000"><br>Stations let you set up presets/instructions that you or another agent can spawn workers at. Nearby screens link so workers always use the ones you set up for them</td>
</tr></table>

<br><br><br>

<h6 id="world-agents"></h6>

<img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/readme/title-world-agents.png" alt="World agents" width="838">

<table><tr>
<td align="left" valign="top" width="63.2%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/mine-timelapse.webp" alt="A world agent mining, as a timelapse" width="2000"><br><b>World agents</b> are able to do anything a player can in the game by writing code and see the world through images and/or text. Put them in <b>adventure, survival or creative mode</b> (with or without commands)</td>
<td align="left" valign="top" width="36.8%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/worldagentsplayingworkingtogether.webp" alt="Two agents working together" width="2000"><br>They'll work together if you tell them to</td>
</tr></table>

<br>

<table><tr>
<td align="left" valign="top" width="33.3%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/worldagentinventory.webp" alt="A world agent's inventory" width="2000"><br>They have an inventory, hp and hunger. Shift + right click to trade with them</td>
<td align="left" valign="top" width="33.3%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/ward.webp" alt="A Guardian Ward's protected area" width="2000"><br>Guardian Wards create protected areas that agents can't build or break within</td>
<td align="left" valign="top" width="33.3%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/worldagentsidebarandcamera.webp" alt="The world agent sidebar with Undo and Keep going" width="2000"><br>Undo for creative builds just in case. Use "keep going" mode if you find them stopping during ambitious or open-ended tasks</td>
</tr></table>

<br>

<table><tr>
<td align="left" valign="top" width="38.5%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/beesprompt.webp" alt="Asking an agent for bottled bees" width="2000"><br>Modify the game without leaving it just by saying what you want</td>
<td align="left" valign="top" width="61.5%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/beesrecording.webp" alt="Throwing the bottled bees in game" width="2000"><br>They'll create and apply resource and data packs on the fly, even KubeJS scripts for new items and blocks if you have it installed</td>
</tr></table>

<br><br><br>

<h6 id="multiplayer"></h6>

<img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/readme/title-multiplayer.png" alt="Multiplayer" width="838">

<table><tr>
<td align="left" valign="top" width="100%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/multiplayerdemo.webp" alt="Two players with their agents" width="2000"><br>In multiplayer, your agents go through your client so you can control how much access others have to your agents/screens. Servers need the mod installed to relay where agents are/what they say, but don't run anything other than Minecraft. For obvious reasons you should still only do this with people you trust. See the <a href="https://github.com/TooManyAgents/TooManyAgents/blob/main/docs/multiplayer.md">hosting guide</a></td>
</tr></table>

<br><br><br>

<h6 id="customizing"></h6>

<img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/readme/title-customizing.png" alt="Customizing" width="838">

<table><tr>
<td align="left" valign="top" width="50%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/settingsagents.webp" alt="Agent settings" width="2000"><br>Everything is very configurable. Agents spawned with the mod can change settings for you (besides anything that gives them more access), orchestrate other agents (even ones on other machines), or tell you anything you need to know about the mod</td>
<td align="left" valign="top" width="50%"><img src="https://raw.githubusercontent.com/TooManyAgents/TooManyAgents/main/docs/images/webp/bb.webp" alt="bb" width="2000"><br>Built on top of <a href="https://getbb.app/">bb</a> to put all your agents under one surface. bb has an excellent <a href="https://getbb.app/marketplace">plugin system</a> you can use to do things like connect a custom agent or your own STT provider. Even the Minecraft bridge itself is a plugin. A separate bb instance runs behind the scenes and stops when you close the modded client by default</td>
</tr></table>

<br>
