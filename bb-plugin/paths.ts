import { posix, win32 } from "node:path";

// Paths belong to BB hosts, which need not use the server's operating system.
export function pathStyle(path: string) {
  return /^[a-z]:[\\/]|^\\\\/i.test(path) ? win32 : posix;
}

export function isAbsolutePath(path: string) {
  return pathStyle(path).isAbsolute(path);
}

// A Unix shell on Windows, such as Git Bash, writes C:\Users as /c/Users. Beside a Windows folder, that is what it means.
export function hostPath(root: string, path: string) {
  const drive = pathStyle(root) === win32 ? /^\/([a-z])(?:\/|$)/i.exec(path) : null;
  return drive ? win32.join(`${drive[1]!.toUpperCase()}:\\`, path.slice(2)) : path;
}

/** Whether two absolute paths name the same folder, by their machine's rules. */
export function samePath(a: string, b: string) {
  return relativeInside(a, b) === "";
}

export function relativeInside(root: string, path: string): string | null {
  const paths = pathStyle(root);
  if (!isAbsolutePath(root) || !isAbsolutePath(path) || pathStyle(path) !== paths) return null;
  const relative = paths.relative(root, path);
  if (relative === ".." || relative.startsWith(`..${paths.sep}`) || paths.isAbsolute(relative)) return null;
  // BB's file routes require forward slashes, even for a Windows host.
  return relative.split(paths.sep).join("/");
}

const WORLD = /(?:^|[\\/])(?:\.too-many-agents|too-many-agents[\\/]local)[\\/](workspaces|own-folders)[\\/][0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}(?:[\\/](.*))?$/i;

/** Whether a folder is a world's shared workspace, which the game keeps beside every other world's. */
export function worldWorkspace(path: string) {
  const [, kind, below] = WORLD.exec(path) ?? [];
  return kind?.toLowerCase() === "workspaces" && !below;
}

/** Whether a folder is a world's own, or one of its agents' own, or in one of them. */
export const inWorld = (folder: string) => WORLD.test(folder);
