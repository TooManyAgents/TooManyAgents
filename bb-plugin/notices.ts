import type { Agent, ObjectValue } from "./protocol.js";

const modes: Record<string, string> = {
  adventure: "Adventure - you can be hurt and get hungry; you use what's there but can't build or break",
  survival: "Survival - you can be hurt and get hungry; you gather and craft what you build with",
  survival_invulnerable: "Survival (invulnerable) - Survival, but you can't be hurt and don't get hungry",
  creative: "Creative - you can't be hurt, can fly, and can take any item",
  creative_commands: "Creative + commands - Creative, and you can run commands",
};
const mode = (settings: ObjectValue) => modes[String(settings.mode ?? "survival")] ?? String(settings.mode);
/** minecraft:glow_squid reads as "a glow squid". */
function body(settings: ObjectValue) {
  const name = String(settings.body ?? "").replace(/^.*:/, "").replaceAll("_", " ");
  return `${/^[aeiou]/.test(name) ? "an" : "a"} ${name}`;
}

/** What a world agent is told on its first message. */
export function intro(agent: Agent) {
  return `Your name is ${agent.name} and you are playing minecraft as ${body(agent.settings)} mob. Your game mode is ${mode(agent.settings)}.`;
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
