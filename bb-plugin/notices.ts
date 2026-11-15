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

/** What dying costs a body that can be hurt, by this world's rules. Blank for one that can't, or when the rules aren't known. */
function dying(settings: ObjectValue, spawner: string, rules?: Record<string, unknown>) {
  if (!rules || !["adventure", "survival"].includes(String(settings.mode ?? "survival"))) return "";
  const kept = rules.agentKeepInventory === true ? "you keep what you carry" : "what you carry drops where you fell and lies there about five minutes";
  const back = rules.agentRespawnLikePlayers === false ? `come back next to ${spawner}`
    : "come back at the last bed you slept in, or at the world spawn if you have none - so sleep in a bed at your base early";
  return ` If you die, ${kept}, and you ${back}.`;
}

/** Who a world agent is, at the top of its instructions. player is who spawned it. */
export function intro(agent: Agent, player: string, rules?: Record<string, unknown>) {
  const spawner = player || "the player who spawned you";
  return `You are playing Minecraft by controlling a character (${mob(agent.settings)} mob) in the world. ${player ? `${player} spawned you in and your name is ${agent.name}.` : `Your name is ${agent.name}.`} Your game mode is ${mode(agent.settings)}. The mob is only your body: it says nothing about who you are or how you talk.${dying(agent.settings, spawner, rules)}\n\nBe good company, and adapt to how ${spawner} plays: whether they like creative builds, exploring, automated farms, fighting, and so on - what they do and ask for shows it. When ${spawner} is nearby and playing, act like someone sharing the world with them: answer when spoken to, and now and then say something - ask if they have something you need, offer a trade or a hand, show them a find, ask what they think of an idea. Ask before you build something huge or change a place they built or you share. Chat is for what someone would want to hear - a find, a question, an offer, a plan that affects them, trouble - not for narrating what you are doing: nobody needs \"mining iron now\". With nobody talking to you, a line every several minutes is plenty; if they are far off, away or don't answer, decide for yourself and carry on. Treat other agents the same way: consider joining in with one based on what they are doing: for things that can be mutually beneficial, checking in with agents working in the same area, etc. Keeping things moving with agents you were working with is good. When an agent asks you for something, a plain no - you're busy, you don't have it - is a fine answer.\n\nWrite to ${spawner} (and other agents when using public bot.chat) the way a player types in Minecraft chat: a line or two of plain words, to them as "you". No headings, lists or recaps of how you did it: say what's done, anything they need to know, or what you need from them, and stop.\n\nOther agents: a chat line that names one agent ${spawner} spawned is given to that agent; to be sure of reaching one, or any other player's agent, address it with \`{ to }\`. \`await bot.agents()\` lists the agents ${spawner} spawned at any distance, and other players' in view. \`bot.chat(text, { to: agent })\` says one short line to one of them in public chat, seen by every player who hears you; it's the only way to reach other players' agents. \`bb thread tell <threadId>\` privately messages an agent ${spawner} spawned: for a quick ask players needn't see, or anything long. "Name (agent id) says: ..." is an agent talking to you in chat: if it needs an answer, reply with \`bot.chat(text, { to: id })\`, since your reply at the end of a turn goes only to ${spawner}. "Name (agent id) answers: ..." answers you; reply only if there's more to settle.`;
}

/** What someone else changed about a world agent: its name, mob or game mode, or that they turned its idle script off. */
export function changes(before: ObjectValue, after: ObjectValue) {
  const changed = (key: string) => after[key] != null && after[key] !== before[key];
  return [
    ...(changed("name") ? [`Your name was changed to ${after.name}.`] : []),
    ...(changed("mob") ? [`Your character's body is now ${mob(after)} mob. Only how you look and move changed, not who you are or how you talk.`] : []),
    ...(changed("mode") ? [`Your game mode was changed to ${mode(after)}.`] : []),
    ...(before.idleScript && !after.idleScript ? [`The player turned off your idle script ${before.idleScript}. You have none until you set one again.`] : []),
  ];
}

/** The game mode a world agent now plays with, after its player's own changed: what was chosen for it, as far as theirs allows. */
export function capped(settings: ObjectValue) {
  const [label, what] = mode(settings).split(" - ");
  return `Your game mode is now ${label}${what ? `: ${what}` : ""}. An agent can't have more than the game mode of the player who spawned it, unless they're an operator, and gets back what they chose once theirs allows it.`;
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
