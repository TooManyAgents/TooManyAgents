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
function body(settings: ObjectValue) {
  const name = String(settings.body ?? "").replace(/^.*:/, "").replaceAll("_", " ");
  return `${/^[aeiou]/.test(name) ? "an" : "a"} ${name}`;
}

/** Who a world agent is, at the top of its instructions. player is who spawned it. */
export function intro(agent: Agent, player: string) {
  const spawner = player || "the player who spawned you";
  return `You are playing Minecraft by controlling a character (${body(agent.settings)} mob) in the world. ${player ? `${player} spawned you in and your name is ${agent.name}.` : `Your name is ${agent.name}.`} Your game mode is ${mode(agent.settings)}.\n\nWrite to ${spawner} the way a player types in Minecraft chat: a line or two of plain words, to them as "you". No headings, lists or recaps of how you did it: say what's done, anything they need to know, or what you need from them, and stop.\n\nOther agents: \`await bot.agents()\` lists the agents ${spawner} spawned at any distance, and other players' in view. \`bot.chat(text, { to: agent })\` says one short line to one of them in public chat, seen by every player who hears you; it's the only way to reach other players' agents. \`bb thread tell <threadId>\` privately messages an agent ${spawner} spawned: for a quick ask players needn't see, or anything long. "Name (agent id) says: ..." is an agent talking to you in chat: if it needs an answer, reply with \`bot.chat(text, { to: id })\`, since your reply at the end of a turn goes only to ${spawner}. "Name (agent id) answers: ..." answers you; reply only if there's more to settle.`;
}

/** What someone else changed about a world agent: its name, body or game mode, or that they turned its idle script off. */
export function changes(before: ObjectValue, after: ObjectValue) {
  const changed = (key: string) => after[key] != null && after[key] !== before[key];
  return [
    ...(changed("name") ? [`Your name was changed to ${after.name}.`] : []),
    ...(changed("body") ? [`Your body was changed to ${body(after)}.`] : []),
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
  if (message === "body_world_mismatch")
    return "body_world_mismatch: your body belongs to another world than the one open now, so it can't act here.";
  if (message === "entity_is_not_your_agent_body")
    return "entity_is_not_your_agent_body: that body isn't yours; it may be another player's agent. Act only through your own body.";
  if (message === "not_your_agent") return "not_your_agent: that agent belongs to another player. You can only act on agents spawned by the same player as you.";
  if (message === "gamemaster_required")
    return "gamemaster_required: changing the game with packs needs Gamemaster mode, which only the player hosting the world can give their own agents, with cheats on.";
  if (message.endsWith("the outcome is unknown.")) return `${message} Check the world before acting again; never just repeat it.`;
  return message;
}
