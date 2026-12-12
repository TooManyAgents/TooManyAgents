![Too Many Agents](docs/images/banneralpha.webp)

**Too Many Agents** is a Minecraft mod that lets you spawn coding agents like Claude Code, Codex, and dozens more as mobs that you control by talking to.

You can either have agents play (even modify) the game, or do actual work with flexible orchestration and in-game workspace tools.

There is typically no setup required beyond installing the mod, all you have to do is be signed in to whichever providers' CLIs you want to use. It works by running [bb](https://getbb.app) as middleware between the game and your agents. Your subscriptions work and are safe to use since the official harnesses are used.

The first time you use agents, the mod asks to download Node.js from nodejs.org and BB from npm, about 110 MB. Screens ask separately for Chromium, about 150 MB from Maven Central. Each download is pinned and checksummed, kept in `~/.too-many-agents` apart from anything you installed yourself, and shared by every Minecraft instance and version. Saying yes also covers the versions later releases of the mod need, which download in the background as Minecraft starts. Dedicated servers download none of them.

Keep Too Many Agents up to date in each Minecraft instance. The mod cleans up runtime versions it replaces once they're no longer in use. If an instance needs a version that's been replaced, you can keep playing and update the mod in that instance to use the affected feature again.

To get started, press **G** to pull up the chat interface. Alternatively, use **alt**/**option** + right click to spawn, or craft a spawn bow.

Features:

- Talk to agents with voice chat, the game chat, or a familiar sidebar-chat interface
- **World agents** can see and do anything a player can with an extremely refined custom suite of programmatic Minecraft controls
- Agents can play in adventure, survival, or creative (with or without commands)
- Creative mode gets an undo button and placeable wards prevent agents from touching things you don't want them to
- Agents can create and load resource packs, data packs, and KubeJS customizations
- **Project agents** work in folders you give them access to like regular coding agents, but appear as mobs whose behavior you can configure
- **Screens** are placeable web browsers, file viewers, and terminals that you can share with agents
- Stations let you configure presets/instructions and keep agents in a specific area
- Agents can spawn or talk to other agents when you tell them to
- Works in multiplayer with a client relay†, you control how much access others have to your agents and screens

† The server still needs the mod and despite the access controls it is only recommended to do this with people you trust.
