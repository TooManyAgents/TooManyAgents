/**
 * Google Antigravity as a provider, so it works out of the box with the BB the mod brings. Adapted from
 * https://github.com/risonsimon/bb-plugin-antigravity (MIT, Rison Simon).
 *
 * To remove it once BB or Google ship this themselves: delete this folder, icons/antigravity.svg, the manifest's
 * "host" entry, and the registerAntigravity and ANTIGRAVITY_AUTO lines in server.ts and session-auto.ts.
 */
import type { BbPluginApi } from "@get-bb/plugin-sdk";
import { describe } from "../../protocol.js";

const ID = "antigravity";

/** Approve for me runs agy in its own Auto mode (see session-auto.ts). */
export const ANTIGRAVITY_AUTO = { [ID]: { option: "mode", on: "auto", off: "default" } };

const SKILL_ROOTS = {
  user: [
    { path: ".agents/skills", recursive: true },
    { path: ".gemini/config/skills", recursive: true },
    { path: ".gemini/skills", recursive: true },
    { path: ".gemini/antigravity-cli/skills", recursive: true },
  ],
  project: [
    { path: ".agents/skills", recursive: true, ancestors: true },
    { path: ".gemini/skills", recursive: true, ancestors: true },
  ],
};

/** Shown only on machines with agy installed. */
export function registerAntigravity(bb: BbPluginApi) {
  try {
    bb.providers.register({
      id: ID,
      displayName: "Antigravity",
      family: "acp",
      icon: "./icons/antigravity.svg",
      strings: {
        signInHint: "Run agy in a terminal on that machine to sign in to Antigravity.",
        expiredHint: "Your Antigravity sign-in expired. Run agy in a terminal on that machine, then try again.",
        installUrl: "https://antigravity.google/docs/getting-started",
      },
      experimental_visibility: "installed",
      experimental_nativeSkillRoots: SKILL_ROOTS,
      experimental_bridgeOptions: {
        acpDialect: ID,
        acpLaunchSpec: {
          displayName: "Antigravity",
          command: "agy",
          args: ["acp"],
          env: {},
          // agy reads this as a flag of acp.
          permissionCli: { full: ["--dangerously-skip-permissions"], insertAfterArgs: 1 },
          nativeSkillRoots: SKILL_ROOTS,
        },
      },
      models: { scope: "host" },
      maintenance: { health: true, usage: true, installation: false },
      capabilities: {
        supportsServiceTier: false,
        supportsNativeUserQuestion: false,
        supportsManualCompaction: false,
        supportsThreadArchive: false,
        supportsThreadRename: false,
        fork: "none",
        permissionModes: ["accept-edits", "full"],
        reasoningLevels: ["low", "medium", "high", "xhigh", "max"],
      },
      composerActions: [],
    });
  } catch (error) {
    // The rest of the mod works without it.
    bb.log.warn(`Could not add Antigravity: ${describe(error)}`);
  }
}
