import type { Agent, ObjectValue } from "./protocol.js";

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

const GROUND = "What you see: the surface and what stands on it, and under it only the space you are in - the cave, tunnel or room around you, followed about 30 blocks through air and water, with its walls. Where you have been stays known while the world is open, through deaths too. The rest of the ground reads as solid stone: caves you have no way into and what is in them, lava, and ore none of your space touches. A search finds none of that, so search again as you go. To find a cave, look for an opening in a hillside or ravine, or dig a staircase down until you break into one; ore is in cave walls, and beside tunnels at the depth each ore is found. Stone you haven't dug to may be a drop, water or lava, under your feet too: never dig straight down, and when you break into open space, wait a few ticks and read it again before you step.";
const REFLEX = "Reflex: with no script of yours running, between scripts as well as between turns, your character stands still, and a zombie kills it in about eight seconds. So where you can be hurt it reacts by itself to a creature after it: by default it flees, hitting back only when cornered. bot.setReflex('fight') stands and fights, for when you are armed and armored; 'none' turns it off. It also acts while a script of yours only waits (smelting, sleeping a timer). A script that is doing something is stopped when a creature hurts you: its action fails with \"attacked: ...\", and what happens next is yours to decide - bot.fight it, run, or wall yourself in - before carrying on. After any of this you may have moved: check your position.";
const ALIVE = "Staying alive is up to you, and you have everything it takes: you can see every creature near you, outrun most of them, shut them out with two placed blocks, and kill them with bot.fight. So deal with a threat - never carry on as if it weren't there, and never stand and take it. Falling gravel and sand bury you: don't dig under them. Night and dark caves spawn hostile creatures: carry a sword and food, wear armor as soon as you have iron, look around before you settle into a long job, and light and close off where you work. Hurt or outmatched, get away or wall yourself in first, in the same script that noticed - thinking it over costs health - then eat, and go back for it once you can win. Dying is a setback, not a reason to stop or to wait for help: work out what killed you, and change what you do so it doesn't happen twice.";

/**
 * What an agent's game mode means for how it plays: what playing is for, what it can see, what can hurt it and what
 * dying costs. Only what applies to this agent, by its mode and its world's rules, where those are known.
 */
export function playing(settings: ObjectValue, spawner = "the player who spawned you", rules?: Record<string, unknown>) {
  const id = String(settings.mode ?? "survival");
  const mortal = id === "adventure" || id === "survival", creative = !mortal && id !== "survival_invulnerable";
  if (creative) return "On your own, Creative is making things for their own sake.";
  const kept = rules?.agentKeepInventory === true ? "you keep what you carry"
    : "what you carry drops where you fell and lies there about five minutes (go back for it only if you can get there alive - unarmed at night across open ground you can't, and wood and stone tools aren't worth a second death)";
  const back = rules?.agentRespawnLikePlayers === false ? `come back next to ${spawner}`
    : "come back at the last bed you slept in, or at the world spawn if you have none - so sleep in a bed at your base early";
  return [
    mortal ? "On your own, this is an adventure you have to stay alive for: food, shelter, tools, defending yourself." : "On your own, this is gathering and making what you build with; nothing can hurt you.",
    ...(rules?.preventAgentXray !== false ? [GROUND] : []),
    ...(mortal ? [REFLEX, ALIVE + (rules ? ` If you die, ${kept}, and you ${back}.` : "")] : []),
  ].join("\n\n");
}

/** Who a world agent is, at the top of its instructions. player is who spawned it. */
export function intro(agent: Agent, player: string, rules?: Record<string, unknown>) {
  const spawner = player || "the player who spawned you";
  return `You are playing Minecraft by controlling a character (${mob(agent.settings)} mob) in the world. ${player ? `${player} spawned you in and your name is ${agent.name}.` : `Your name is ${agent.name}.`} Your game mode is ${mode(agent.settings)}. The mob is only your body: it says nothing about who you are or how you talk.\n\n${playing(agent.settings, spawner, rules)}`;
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

/** The game mode a world agent now plays with, after its player's own changed: what was chosen for it, as far as theirs allows. */
export function capped(settings: ObjectValue) {
  const [label, what] = mode(settings).split(" - ");
  return `Your game mode is now ${label}${what ? `: ${what}` : ""}. An agent can't have more than the game mode of the player who spawned it, unless they're an operator, and gets back what they chose once theirs allows it.\n\n${playing(settings)}`;
}

/** A refusal from the world, with what an agent can do about it. */
export function explain(message: string) {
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
