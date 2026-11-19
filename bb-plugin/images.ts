import { open } from "node:fs/promises";
import { basename, extname, isAbsolute, posix, win32 } from "node:path";
import type { BbPluginApi, PluginAgentToolContext, PluginAgentToolResult } from "@get-bb/plugin-sdk";
import { ApiError, describe, object, type Json, type ObjectValue } from "./protocol.js";

const OPEN_IMAGE = "Open this path with your image-viewing tool (Codex: view_image; Claude Code: Read) to see it.";

export async function saveScreenSnapshot(
  bb: BbPluginApi,
  ctx: PluginAgentToolContext,
  result: PluginAgentToolResult,
): Promise<PluginAgentToolResult> {
  if (typeof result === "string" || result.isError) return result;
  const { path, metadata } = await saveSnapshot(bb, ctx, result, "screen");
  const { url, title, drawing } = metadata;
  return { content: [{ type: "text", text: JSON.stringify({ path, url, title, drawing, message: `Screenshot saved. ${OPEN_IMAGE}` }) }] };
}

/** Saves a result's one PNG to the thread's Attachments folder. The first text part is JSON metadata with `capturedAtMs`. */
async function saveSnapshot(
  bb: BbPluginApi,
  ctx: PluginAgentToolContext,
  result: Exclude<PluginAgentToolResult, string>,
  prefix: string,
) {
  const images = result.content.filter(part => part.type === "image");
  const image = images[0];
  if (images.length !== 1 || !image || image.mimeType !== "image/png" || typeof image.data !== "string")
    throw new ApiError("invalid_snapshot", "Expected one PNG snapshot");
  const text = result.content.find(part => part.type === "text");
  const metadata = text ? object(JSON.parse(text.text), "snapshot metadata") : {};
  const path = await saveImage(bb, ctx.threadId, ctx.signal, image.data, prefix, metadata.capturedAtMs);
  return { path, metadata };
}

/** Saves a base64 PNG or JPEG to the thread's Attachments folder as `<prefix>-<capturedAtMs>.png|jpg` and returns its path. */
export async function saveImage(
  bb: BbPluginApi,
  threadId: string,
  signal: AbortSignal,
  base64: string,
  prefix: string,
  capturedAtMs: unknown,
) {
  if (base64.length > 7 * 1024 * 1024) throw new ApiError("invalid_snapshot", "Snapshot must be a PNG or JPEG under 5 MB");
  const bytes = Buffer.from(base64, "base64");
  const png = bytes.subarray(0, 8).equals(Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]));
  const jpeg = bytes.subarray(0, 3).equals(Buffer.from([0xff, 0xd8, 0xff]));
  if (bytes.length < 8 || bytes.length > 5 * 1024 * 1024 || !png && !jpeg)
    throw new ApiError("invalid_snapshot", "Snapshot must be a PNG or JPEG under 5 MB");
  if (typeof capturedAtMs !== "number" || !Number.isSafeInteger(capturedAtMs) || capturedAtMs <= 0)
    throw new ApiError("invalid_snapshot", "Snapshot is missing its capture timestamp");

  signal.throwIfAborted();
  const storage = await bb.sdk.threads.storageLocation({ threadId });
  // The agent's host may use different path separators from the plugin server.
  const paths = storage.storageRootPath.startsWith("/") ? posix : win32;
  const path = paths.join(storage.storageRootPath, "Attachments", `${prefix}-${capturedAtMs}.${png ? "png" : "jpg"}`);
  signal.throwIfAborted();
  const saved = await bb.sdk.files.write({
    hostId: storage.hostId,
    rootPath: storage.storageRootPath,
    path,
    content: base64,
    contentEncoding: "base64",
    createParents: true,
    expectedSha256: null,
  });
  if (saved.outcome !== "written")
    throw new ApiError("snapshot_exists", "A snapshot already exists at this capture timestamp");
  return path;
}

export function imageUploads(bb: BbPluginApi) {
  return async function withImages<T>(
    projectId: string,
    request: ObjectValue,
    submit: (prepared: ObjectValue) => Promise<T>,
  ): Promise<T> {
    if (!Array.isArray(request.input)) return submit(request);
    const input: Json[] = [];
    for (const value of request.input) {
      const item = object(value, "input item");
      if (item.type !== "localImage" || typeof item.path !== "string" || !isAbsolute(item.path)) {
        input.push(item);
        continue;
      }
      const mimeType = (
        {
          ".png": "image/png",
          ".jpg": "image/jpeg",
          ".jpeg": "image/jpeg",
          ".gif": "image/gif",
          ".webp": "image/webp",
        } as Record<string, string>
      )[extname(item.path).toLowerCase()];
      if (!mimeType) throw new ApiError("invalid_image", "Unsupported image format.");
      const file = await open(item.path, "r").catch((error) => {
        bb.log.warn(`Could not open attached image ${item.path}: ${describe(error)}`);
        throw new ApiError("invalid_image", "An attached image is missing.");
      });
      try {
        const info = await file.stat();
        if (!info.isFile()) throw new ApiError("invalid_image", "Unsupported image format.");
        if (info.size < 1) throw new ApiError("invalid_image", "Image is empty.");
        if (info.size > 5 * 1024 * 1024) throw new ApiError("invalid_image", "Image too large (5 MB max).");
        const uploaded = await bb.sdk.projects.attachments.upload({
          projectId,
          filename: basename(item.path),
          mimeType,
          clientFile: await file.readFile(),
        });
        input.push({ ...item, path: uploaded.path });
      } finally {
        await file.close();
      }
    }
    return submit({ ...request, input });
  };
}
