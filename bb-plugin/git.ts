import type { BbPluginApi } from "@get-bb/plugin-sdk";
import { z } from "zod";

const status = z.discriminatedUnion("outcome", [
  z.object({ outcome: z.literal("available"), workspace: z.object({
    branch: z.object({ currentBranch: z.string().nullable(), defaultBranch: z.string() }),
    workingTree: z.object({ insertions: z.number(), deletions: z.number(), fileCount: z.number(), files: z.array(z.object({
      path: z.string(), insertions: z.number().nullable(), deletions: z.number().nullable(), status: z.string(),
    })) }),
  }) }),
  z.object({ outcome: z.literal("not_applicable") }),
  z.object({ outcome: z.literal("unavailable") }),
]);
const files = z.discriminatedUnion("outcome", [
  z.object({ outcome: z.literal("available"), mergeBaseRef: z.string().nullable(), truncated: z.boolean(), files: z.array(z.object({
    path: z.string(), previousPath: z.string().nullable(), changeKind: z.string(), binary: z.boolean(),
  })) }),
  z.object({ outcome: z.literal("not_applicable") }),
  z.object({ outcome: z.literal("unavailable") }),
]);
const fileSide = z.discriminatedUnion("outcome", [
  z.object({ outcome: z.literal("available"), file: z.object({
    content: z.string(), contentEncoding: z.string(), sizeBytes: z.number(),
  }) }),
  z.object({ outcome: z.literal("unavailable"), code: z.string(), message: z.string() }),
]);

/** Git reads are owned by BB's bundled Git plugin. */
export function git(bb: BbPluginApi) {
  return {
    status(environmentId: string) {
      return bb.sdk.plugins.callRpc({ pluginId: "bb--git", method: "workspaceStatus", input: { environmentId }, outputSchema: status });
    },
    files(environmentId: string, target: { type: "uncommitted" } | { type: "all"; mergeBaseBranch: string }) {
      return bb.sdk.plugins.callRpc({ pluginId: "bb--git", method: "files", input: { environmentId, target, ignoreWhitespace: false }, outputSchema: files });
    },
    fileSide(environmentId: string, query: { path: string; side: "old" | "new" } &
      ({ target: "uncommitted" } | { target: "all"; mergeBaseRef: string })) {
      return bb.sdk.plugins.callRpc({ pluginId: "bb--git", method: "fileSide", input: { environmentId, query }, outputSchema: fileSide });
    },
  };
}
