import type { BbPluginApi } from "@get-bb/plugin-sdk";
import { git } from "./git.js";
import { isAbsolutePath, pathStyle, relativeInside } from "./paths.js";
import { ApiError, string, type ObjectValue } from "./protocol.js";

// Matches the Java viewer's display cap.
const MAX_BYTES = 2 * 1024 * 1024;
const MAX_PATHS = 5000;
// Pages poll up to this many of their files for changes, and the reload that follows reads them from memory.
const WATCHED = 64;
const RECENT_MS = 5000;

/**
 * File screens for folders on BB's other machines. Java pins each screen to a {hostId, root} and confines agents' roots;
 * these calls only read through BB, whose daemon on that machine does the work.
 */
export function remoteFiles(bb: BbPluginApi) {
  const gitApi = git(bb);
  async function machine(hostId: string) {
    const host = await bb.sdk.hosts.get({ hostId });
    if (host.status !== "connected") throw new ApiError("machine_offline", `${host.name} is offline.`);
    return host;
  }

  function inside(root: string, path: string) {
    const absolute = path ? pathStyle(root).join(root, path) : root;
    if (relativeInside(root, absolute) === null) throw new ApiError("outside_root", "Use a path inside the viewed folder.");
    return absolute;
  }

  /** The environment whose repository holds root, and root's folder within it. */
  async function repository(hostId: string, root: string) {
    const rows = [];
    for (let offset = 0; ; offset += 200) {
      const page = await bb.sdk.environments.list({ hostId, limit: 200, offset }).catch(() => []);
      rows.push(...page);
      if (page.length < 200) break;
    }
    let best: { id: string; prefix: string } | null = null;
    for (const row of rows) {
      if (!row.path || row.status === "destroyed") continue;
      const prefix = relativeInside(row.path, root);
      if (prefix !== null && (!best || prefix.length < best.prefix.length)) best = { id: row.id, prefix };
    }
    return best;
  }

  /** Branch compares with the default branch, as BB's own diff does; Uncommitted with HEAD. */
  async function target(environmentId: string, base: string) {
    if (base === "uncommitted") return { type: "uncommitted" as const };
    if (base !== "branch") throw new ApiError("unsupported_base", "On other machines, changes compare with the branch or uncommitted work only.");
    const status = await gitApi.status(environmentId);
    const branch = status.outcome === "available" ? status.workspace.branch?.defaultBranch : null;
    return branch ? { type: "all" as const, mergeBaseBranch: branch } : { type: "uncommitted" as const };
  }

  // BB's daemon refuses reads whose real path leaves rootPath, so symlinks can't escape the viewed folder.
  function readFile(hostId: string, root: string, path: string) {
    return bb.sdk.files.read({ hostId, rootPath: root, path: inside(root, path) });
  }
  const recent = new Map<string, { at: number; size: number; sha256: string; base64: string }>();

  function base64(file: { content: string; contentEncoding: string }) {
    return file.contentEncoding === "base64" ? file.content : Buffer.from(file.content, "utf8").toString("base64");
  }

  return {
    /** Where a path on a machine opens: a folder as itself, a file in its folder. */
    async open(data: ObjectValue) {
      const hostId = string(data.hostId, "hostId");
      const host = await machine(hostId);
      const wanted = typeof data.path === "string" && data.path ? data.path : undefined;
      if (wanted && !isAbsolutePath(wanted)) throw new ApiError("invalid_request", "path must be absolute");
      let root: string, file = "";
      try { root = (await bb.sdk.hosts.directory({ hostId, ...(wanted ? { path: wanted } : {}) })).directory; }
      catch (error) {
        if (!wanted || !String((error as Error).message).includes("not a directory")) throw error;
        const paths = pathStyle(wanted);
        root = (await bb.sdk.hosts.directory({ hostId, path: paths.dirname(wanted) })).directory;
        file = paths.basename(wanted);
      }
      return { hostId, machine: host.name, root, file };
    },

    /** One folder's entries. BB's listing leaves out hidden names. */
    async list(data: ObjectValue) {
      const hostId = string(data.hostId, "hostId");
      await machine(hostId);
      const listing = await bb.sdk.hosts.directory({ hostId, path: inside(string(data.root, "root"), String(data.path ?? "")) });
      return { entries: listing.entries.map((entry) => ({ name: entry.name, kind: entry.kind })) };
    },

    async read(data: ObjectValue) {
      const hostId = string(data.hostId, "hostId"), root = string(data.root, "root");
      await machine(hostId);
      const path = string(data.path, "path"), key = `${hostId}\0${root}\0${path}`;
      const cached = recent.get(key);
      if (cached && Date.now() - cached.at <= RECENT_MS) return { size: cached.size, sha256: cached.sha256, base64: cached.base64 };
      try {
        const file = await readFile(hostId, root, path);
        if (file.sizeBytes > MAX_BYTES) return { size: file.sizeBytes, tooLarge: true };
        return { size: file.sizeBytes, sha256: file.sha256, base64: base64(file) };
      } catch (error) {
        if ((error as { code?: string }).code === "ENOENT" || /does not exist/.test(String((error as Error).message))) return { deleted: true };
        throw error;
      }
    },

    /** Each path's current sha256, or "" when it can't be read. Their contents are kept briefly for the reload a change causes. */
    async versions(data: ObjectValue) {
      const hostId = string(data.hostId, "hostId"), root = string(data.root, "root");
      await machine(hostId);
      const paths = (Array.isArray(data.paths) ? data.paths : []).filter((path): path is string => typeof path === "string").slice(0, WATCHED);
      const versions: Record<string, string> = {};
      for (const [key, entry] of recent) if (Date.now() - entry.at > RECENT_MS) recent.delete(key);
      await Promise.all(paths.map(async (path) => {
        try {
          const file = await readFile(hostId, root, path);
          versions[path] = file.sha256;
          if (file.sizeBytes <= MAX_BYTES)
            recent.set(`${hostId}\0${root}\0${path}`, { at: Date.now(), size: file.sizeBytes, sha256: file.sha256, base64: base64(file) });
        } catch { versions[path] = ""; }
      }));
      return { versions };
    },

    /** Paths under root, from its repository's index when it has one. */
    async search(data: ObjectValue) {
      const hostId = string(data.hostId, "hostId"), root = string(data.root, "root"), query = String(data.query ?? "");
      await machine(hostId);
      const repo = await repository(hostId, root);
      if (!repo || !query) return { paths: [], directories: [], indexed: false };
      const found = await bb.sdk.environments.paths({
        environmentId: repo.id, query, limit: String(MAX_PATHS), includeFiles: "true", includeDirectories: "true",
      });
      const prefix = repo.prefix ? repo.prefix + "/" : "";
      const paths: string[] = [], directories: string[] = [];
      for (const entry of found.paths) {
        if (!entry.path.startsWith(prefix)) continue;
        (entry.kind === "directory" ? directories : paths).push(entry.path.slice(prefix.length).replace(/\/$/, ""));
      }
      return { paths, directories, indexed: true, partial: found.truncated };
    },

    /** Changed files under root, in the viewer's own shape. */
    async changes(data: ObjectValue) {
      const hostId = string(data.hostId, "hostId"), root = string(data.root, "root"), base = String(data.base || "branch");
      await machine(hostId);
      const repo = await repository(hostId, root);
      if (!repo) return { git: false };
      const diff = await gitApi.files(repo.id, await target(repo.id, base));
      if (diff.outcome !== "available") return { git: false };
      const prefix = repo.prefix ? repo.prefix + "/" : "";
      const changes: { path: string; kind: string; notice: string | null }[] = [];
      const add = (path: string, kind: string, notice: string | null = null) => {
        if (path.startsWith(prefix)) changes.push({ path: path.slice(prefix.length), kind, notice });
      };
      for (const file of diff.files) {
        if (file.previousPath && file.previousPath !== file.path) { add(file.previousPath, "deleted"); add(file.path, "added"); }
        else add(file.path, ["added", "deleted", "modified"].includes(file.changeKind) ? file.changeKind : "modified",
          file.binary ? "Binary file" : null);
      }
      return { git: true, base: base === "uncommitted" ? "uncommitted" : "branch", changes, trackedPaths: [], partial: diff.truncated,
        notices: [], mergeBaseRef: "mergeBaseRef" in diff ? diff.mergeBaseRef : null };
    },

    /** Both sides of one changed file. */
    async diff(data: ObjectValue) {
      const hostId = string(data.hostId, "hostId"), root = string(data.root, "root"), base = String(data.base || "branch");
      await machine(hostId);
      const repo = await repository(hostId, root);
      if (!repo) throw new ApiError("no_repository", "Git is unavailable for this folder.");
      const path = (repo.prefix ? repo.prefix + "/" : "") + string(data.path, "path");
      const chosen = await target(repo.id, base);
      const ref = chosen.type === "all"
        ? { target: "all" as const, mergeBaseRef: string(data.mergeBaseRef, "mergeBaseRef") }
        : { target: "uncommitted" as const };
      const side = async (which: "old" | "new") => {
        try {
          const result = await gitApi.fileSide(repo.id, { ...ref, path, side: which });
          if (result.outcome !== "available") return null;
          const file = result.file;
          return file.sizeBytes > MAX_BYTES ? { size: file.sizeBytes, tooLarge: true } : { size: file.sizeBytes, base64: base64(file) };
        } catch { return null; }
      };
      return { old: await side("old"), new: await side("new") };
    },
  };
}
