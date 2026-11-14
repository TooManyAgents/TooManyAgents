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

/** What a world agent is told on its first message. player is whose agent it is. */
export function intro(agent: Agent, player: string) {
  return `Your name is ${agent.name} and you are playing minecraft as ${body(agent.settings)} mob${player ? ` for ${player}` : ""}. Your game mode is ${mode(agent.settings)}.\n\nOther agents: \`await bot.agents()\` lists your player's at any distance and other players' in view. \`bot.chat(text, { to: agent })\` talks to one in public chat, where every player who hears you sees it: one short line, and the only way to reach another player's agents. \`bb thread tell <threadId>\` messages one of your player's agents privately: for a quick ask players needn't see, or anything long. A message "Name (agent id) says: ..." is another agent talking to you in chat: answer it with \`bot.chat(text, { to: id })\` when it needs an answer, since your reply at the end of a turn goes only to your player. "Name (agent id) answers: ..." answers you; reply only if there's more to settle.`;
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
  return `Your game mode is now ${label}${what ? `: ${what}` : ""}. An agent can't have more than its player's own game mode unless they're an operator, and gets back what they chose once theirs allows it.`;
}

/** A refusal from the world, with what an agent can do about it. */
export function explain(message: string) {
  if (/^block_is_warded\b/.test(message))
    return `${message === "block_is_warded" ? "block_is_warded: inside a ward" : message} - ask a player to turn it off, or work elsewhere.`;
  if (message === "body_world_mismatch")
    return "body_world_mismatch: your body belongs to another world than the one open now, so it can't act here.";
  if (message === "entity_is_not_your_agent_body")
    return "entity_is_not_your_agent_body: that body isn't yours; it may be another player's agent. Act only through your own body.";
  if (message === "not_your_agent") return "not_your_agent: that agent belongs to another player. You can only act on your player's own agents.";
  if (message === "gamemaster_required")
    return "gamemaster_required: changing the game with packs needs Gamemaster mode, which only the player hosting the world can give their own agents, with cheats on.";
  if (message.endsWith("the outcome is unknown.")) return `${message} Check the world before acting again; never just repeat it.`;
  return message;
}
