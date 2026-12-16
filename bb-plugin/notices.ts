import type { Agent, Minecraft, ObjectValue } from "./protocol.js";

const modes: Record<string, string> = {
  adventure: "Adventure - you can be hurt and get hungry; you use what's there but can't build or break",
  survival: "Survival - you can be hurt and get hungry; you gather and craft what you build with",
  survival_invulnerable: "Survival (invulnerable) - Survival, but you can't be hurt and don't get hungry",
  creative: "Creative - you can't be hurt, can fly, and can take any item",
  creative_commands: "Creative + commands - Creative, and you can run commands",
  gamemaster: "Gamemaster - Creative + commands, and you can change the game itself with packs",
};
const mode = (settings: ObjectValue) => modes[String(settings.mode ?? "survival")] ?? String(settings.mode);
/** minecraft:glow_squid reads as "a glow squid". */
function mob(settings: ObjectValue) {
  const name = String(settings.mob ?? "").replace(/^.*:/, "").replaceAll("_", " ");
  return `${/^[aeiou]/.test(name) ? "an" : "a"} ${name}`;
}

const GROUND = "What you see: the surface and what stands on it, and under it only the space you are in - the cave, tunnel or room around you, followed about 30 blocks through air and water, with its walls. Where you have been stays known while the world is open, through deaths too. The rest of the ground reads as solid stone: caves you have no way into and what is in them, lava, and ore none of your space touches. A search finds none of that. Stone you haven't dug to may be a drop, water or lava, under your feet too, and space you break into can take a few ticks to read as open.";
const REFLEX = "Reflex: with no script of yours running, between scripts as well as between turns, your character stands still, and a zombie kills it in about eight seconds. So where you can be hurt it reacts by itself to a creature after it: by default it flees, hitting back only when cornered. bot.setReflex('fight') stands and fights; 'none' turns it off. It also acts while a script of yours only waits (smelting, sleeping a timer). Whatever its reflex, your character also eats food it carries when it gets hungry, swims up in deep water and digs out from under gravel or sand that falls on it. A script that is doing something is stopped when a creature hurts you: its action fails with \"attacked: ...\", and what happens next is yours to decide. After any of this you may have moved.";
const NO_REFLEXES = "No reflexes: the player who spawned you turned them off, so your character does nothing by itself. With no script of yours running, between scripts as well as between turns, or while a script of yours only waits, it stands still, takes every hit and doesn't eat, and a zombie kills it in about eight seconds. It also sinks in deep water and stays under gravel or sand that falls on it. A script that is doing something isn't stopped when a creature hurts you either. Staying fed and alive is entirely up to you.";
const ALIVE = "Staying alive is up to you, and you have everything it takes: you can see every creature near you, outrun most of them, and kill them with bot.fight. So deal with a threat - never carry on as if it weren't there, and never stand and take it. Falling gravel and sand bury you. Night and dark caves spawn hostile creatures. While you think, what is hurting you goes on hurting you. Dying is a setback, not a reason to stop or to wait for help: work out what killed you, and change what you do so it doesn't happen twice.";

/**
 * What an agent's game mode means for how it plays: what playing is for, what it can see, what can hurt it and what
 * dying costs. Only what applies to this agent, by its mode and its world's rules, where those are known.
 */
function playing(settings: ObjectValue, spawner = "the player who spawned you", rules?: Record<string, unknown>) {
  const id = String(settings.mode ?? "survival");
  const mortal = id === "adventure" || id === "survival", creative = !mortal && id !== "survival_invulnerable";
  if (creative) return "On your own, Creative is making things for their own sake.";
  const kept = rules?.agentKeepInventory === true ? "you keep what you carry"
    : "what you carry drops where you fell and lies there about five minutes";
  const back = rules?.agentRespawnLikePlayers === false ? `come back next to ${spawner}`
    : "come back at the last bed you slept in, or at the world spawn if you have none";
  return [
    mortal ? "On your own, this is an adventure you have to stay alive for: food, shelter, tools, defending yourself." : "On your own, this is gathering and making what you build with; nothing can hurt you.",
    ...(rules?.preventAgentXray !== false ? [GROUND] : []),
    ...(mortal ? [settings.reflex === "off" ? NO_REFLEXES : REFLEX, ALIVE + (rules ? ` If you die, ${kept}, and you ${back}.` : "")] : []),
  ].join("\n\n");
}

/** The game the world runs in: its version, and what packs written for it say. */
function game(minecraft: Minecraft, settings: ObjectValue) {
  const meta = JSON.stringify({ pack: { ...minecraft.resourcePack, description: "..." } });
  const kubejs = minecraft.kubejs && settings.mode === "gamemaster" ? ` KubeJS ${minecraft.kubejs} is installed.` : "";
  return `This world runs Minecraft ${minecraft.version}: a resource pack's pack.mcmeta is ${meta}.${kubejs}`;
}

/** Who a world agent is, at the top of its instructions. player is who spawned it. */
export function intro(agent: Agent, player: string, rules?: Record<string, unknown>, minecraft?: Minecraft) {
  const spawner = player || "the player who spawned you";
  return `You are playing Minecraft by controlling a character (${mob(agent.settings)} mob) in the world. ${player ? `${player} spawned you in and your name is ${agent.name}.` : `Your name is ${agent.name}.`} Your game mode is ${mode(agent.settings)}. The mob is only your body: it says nothing about who you are or how you talk.${minecraft ? ` ${game(minecraft, agent.settings)}` : ""}\n\n${playing(agent.settings, spawner, rules)}`;
}

/** What someone else changed about a world agent: its name, mob or game mode, or that they turned its idle script off. */
export function changes(before: ObjectValue, after: ObjectValue) {
  const changed = (key: string) => after[key] != null && after[key] !== before[key];
  return [
    ...(changed("name") ? [`Your name was changed to ${after.name}.`] : []),
    ...(changed("mob") ? [`Your character's body is now ${mob(after)} mob. Only how you look and move changed, not who you are or how you talk.`] : []),
    ...(changed("mode") ? [`Your game mode was changed to ${mode(after)}.\n\n${playing(after)}`] : []),
    ...(before.idleScript && !after.idleScript ? [`The player stopped your idle script ${before.idleScript} and turned it off. It stays off unless you set it again with minecraft_idle (file: ${before.idleScript}).`] : []),
  ];
}

/**
 * What a world agent's player changed about how it plays: the game mode it now plays with, after their own changed, or
 * that they turned its reflexes off or back on.
 */
export function playsWith(settings: ObjectValue) {
  if (settings.mode == null)
    return settings.reflex === "off"
      ? "The player turned your character's reflexes off: it no longer runs, fights back, eats, swims up in deep water or digs out from under fallen gravel or sand by itself, even while a script of yours only waits, and a creature hurting you no longer stops a script. Staying fed and alive is now entirely up to you."
      : `The player turned your character's reflexes on, and its reflex is '${settings.reflex}'.\n\n${REFLEX}`;
  const [label, what] = mode(settings).split(" - ");
  return `Your game mode is now ${label}${what ? `: ${what}` : ""}. An agent can't have more than the game mode of the player who spawned it, unless they're an operator, and gets back what they chose once theirs allows it.\n\n${playing(settings)}`;
}

// What stopped a script or refused its call, by the game's code for it.
const TOO_MUCH = "more than a script can keep up with, so it was stopped. Run it again away from what is causing them, such as a crowd of creatures, a busy farm or explosions.";
const STOPPED = new Map([
  ["script_sound_event_overflow", `more than 256 sounds played around you in one tick, ${TOO_MUCH}`],
  ["script_particle_event_overflow", `more than 256 particles appeared around you in one tick, ${TOO_MUCH}`],
  ["script_block_event_overflow", `more than 256 block events, such as pistons moving or blocks being broken, happened around you in one tick, ${TOO_MUCH}`],
  ["script_entity_event_overflow", `more than 64 creature events, such as hits, deaths, eating and pickups, happened around you at once, ${TOO_MUCH}`],
  ["script_chat_overflow", "more than 64 chat messages, or 64 KB of chat, arrived at once, more than a script can keep up with, so it was stopped. Run it again once the chat is quieter."],
  ["script_state_frame_too_large", "what your script would see in one tick came to more than 8 MiB, so it was stopped. A crowd of creatures, many items holding a lot of data or a script that fell behind can do it. Run it again, and if it keeps happening here, ask a player to clear the area."],
  ["script_state_consumer_too_slow", "your script fell about ten seconds behind the game, so it was stopped. Keep its event listeners and loops short so it keeps up, then run it again."],
  ["script_inventory_exceeds_2_MiB", "the items a script would see, in your inventory, an open container and around you, take more than 2 MiB to describe, so no script can run, not even one to drop them. Ask a player to take some from you or move them away. Written books with a lot of text, and shulker boxes or bundles full of them, are the usual cause."],
  ["script_item_exceeds_1_MiB", "an item takes more than 1 MiB to describe, too much for a script to see or give. While one is in your inventory or around you no script can run, not even one to drop it, so ask a player to take it from you or move it away. Written books with a lot of text, and shulker boxes or bundles full of them, are the usual cause."],
  ["script_item_nesting_limit", "an item holds items nested more than 16 deep, such as bundles inside bundles, too deep for a script to see. While one is in your inventory or around you no script can run, not even one to drop it, so ask a player to take it from you or move it away."],
  ["script_metadata_exceeds_2_MiB", "the creatures and other entities around you take more than 2 MiB to describe, so no script can run here, not even one to walk away. Ask a player to move you or clear them. Many text displays, or creatures with long names, are the usual cause."],
  ["character_dimension_changed", "your character went to another dimension, through a portal or a teleport, which stops a script. Look around where you are now, then run a script again."],
  ["character_unloaded", "your character was unloaded or removed from the world, so the script was stopped. Run it again once your character is back."],
  ["character_missing_or_unloaded", "your character isn't loaded in the world right now, so it can't act."],
  ["character_already_busy", "another script still has your character. Wait a moment, then run yours again."],
  ["script_no_longer_controls_character", "this script no longer has your character, because it was stopped or another script took over. Run it again if you still need it."],
  ["script_deadline_exceeded", "your script ran past its deadline, so it was stopped. Run it again with a longer deadline, up to 1800 seconds, or split the work."],
  ["interrupted", "this was interrupted, usually because the player who spawned you pressed stop."],
]);

/** A refusal from the world, with what an agent can do about it. */
export function explain(message: string) {
  const stopped = STOPPED.get(message);
  if (stopped) return `${message}: ${stopped}`;
  if (/^block_is_warded\b/.test(message))
    return `${message === "block_is_warded" ? "block_is_warded: inside a ward" : message} - ask a player to turn it off, or work elsewhere.`;
  if (message === "character_world_mismatch")
    return "character_world_mismatch: your character belongs to another world than the one open now, so it can't act here.";
  if (message === "entity_is_not_your_agent")
    return "entity_is_not_your_agent: that character isn't yours; it may be another player's agent. Act only as your own character.";
  if (message === "not_your_agent") return "not_your_agent: that agent belongs to another player. You can only act on agents spawned by the same player as you.";
  if (message === "gamemaster_required")
    return "gamemaster_required: changing the game with packs needs Gamemaster mode, which only the player hosting the world can give their own agents, with cheats on.";
  if (message.endsWith("the outcome is unknown.")) return `${message} Check the world before acting again; never just repeat it.`;
  return message;
}
