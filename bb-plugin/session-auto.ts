import type { BbPluginApi } from "@get-bb/plugin-sdk";
import { ANTIGRAVITY_AUTO } from "./providers/antigravity/index.js";

/**
 * Approve for me ("auto") for providers whose agent reviews its own actions in a session mode BB doesn't map yet.
 * Such an agent runs on BB's accept-edits with that mode on: it approves routine actions itself and asks about the
 * rest as ordinary approvals. Drop a provider's entry once BB offers auto for it.
 */
const SESSION_AUTO: Record<string, { option: string; on: string; off: string }> = {
  ...ANTIGRAVITY_AUTO,
};

/** BB's permission modes, least access first. */
const ORDER = ["accept-edits", "auto", "full"] as const;

type SessionOption = { id: string; type: string; values?: { id: string }[] };
type Catalog = { models: { sessionOptions?: SessionOption[] }[] };

/** Whether the provider's agent offers its auto mode; some accounts lack it. catalog: this provider's models. */
function offersAuto(providerId: string, catalog: Catalog) {
  const entry = SESSION_AUTO[providerId];
  return !!entry && catalog.models.some((model) => model.sessionOptions?.some((option) =>
    option.id === entry.option && option.values?.some((value) => value.id === entry.on)));
}

/** The provider's permission modes in BB's order, with auto when its agent offers it. */
export function modesFor(providerId: string, modes: readonly string[], catalog: Catalog): string[] {
  return ORDER.filter((mode) => modes.includes(mode) || mode === "auto" && offersAuto(providerId, catalog));
}

/** The most access these modes allow without going past the one wanted, if any. */
export function atMost(wanted: string, modes: readonly string[]) {
  return ORDER.slice(0, ORDER.indexOf(wanted as (typeof ORDER)[number]) + 1).reverse().find((mode) => modes.includes(mode));
}

/** Whether the provider's auto is its agent's own mode, which BB's per-machine ceiling doesn't hold. */
export const sessionAuto = (providerId: string) => providerId in SESSION_AUTO;

/** What BB gets for a permission mode: unchanged, or accept-edits with the agent's own mode set either way. */
export function forBb(providerId: string, permissionMode: string) {
  const entry = SESSION_AUTO[providerId];
  if (!entry) return { permissionMode };
  const auto = permissionMode === "auto";
  return {
    permissionMode: auto ? "accept-edits" : permissionMode,
    sessionOptions: { [entry.option]: auto ? entry.on : entry.off },
    auto,
  };
}

/** Whether a machine is held to accept-edits. BB holds its own modes to that, but not an agent's own auto mode. */
export async function cappedAtAcceptEdits(bb: BbPluginApi, hostId: string) {
  return (await bb.sdk.hosts.get({ hostId })).maxPermissionMode === "accept-edits";
}

/** Whether the machine a conversation runs on is held to accept-edits. */
export async function threadCapped(bb: BbPluginApi, thread: { environmentId?: string | null }) {
  return !!thread.environmentId && await cappedAtAcceptEdits(bb, (await bb.sdk.environments.get({ environmentId: thread.environmentId })).hostId);
}

/** Marks a conversation BB runs on accept-edits that the player chose auto for, since BB doesn't report session options back. */
export const autoKey = (threadId: string) => `session-auto:${threadId}`;

/**
 * Such an agent's own auto mode still asks before each call to the game's tools. Java checks every one of them
 * (the world tools, and the screen tools behind its screen permissions), so with Approve for me the game allows them;
 * the agent's mode still decides everything else. A tool added to tools.json joins this set, so it must be checked
 * in Java too. A machine lowered to accept-edits since stops it.
 */
export function approveGameTools(bb: BbPluginApi, gameTools: ReadonlySet<string>) {
  bb.events.on("interaction.pending", async ({ thread, interaction }) => {
    const payload = interaction.payload as { kind?: string; subject?: { kind?: string; tool?: string } };
    if (payload.kind !== "approval" || payload.subject?.kind !== "tool_use" || !gameTools.has(payload.subject.tool ?? "")) return;
    if (!await bb.storage.kv.get<boolean>(autoKey(thread.id)) || await threadCapped(bb, thread)) return;
    await bb.sdk.threads.interactions.resolve({ threadId: thread.id, interactionId: interaction.id, resolution: { decision: "allow_once", grantedPermissions: null } })
      .catch((error: unknown) => bb.log.warn(`Could not allow a game tool: ${error instanceof Error ? error.message : String(error)}`));
  });
}
