import type { BbPluginApi } from '@get-bb/plugin-sdk';
import { Worker } from 'node:worker_threads';
import { hostPath, isAbsolutePath, pathStyle, relativeInside } from './paths.js';
import { lookup } from 'node:dns/promises';
import { isIP } from 'node:net';
import { request as httpRequest } from 'node:http';
import { request as httpsRequest } from 'node:https';
import { ApiError, describe } from './protocol.js';

const LIMIT = 5 * 1024 * 1024;
type Asset = {base64:string; mimeType:string; density?:number};

/** A failure the player reads as it is, in place of the asset or above the chat. */
const shown = (message: string) => new ApiError('chat_asset', message);

export function chatAssets(bb: BbPluginApi) {
  const workers = new Set<Worker>();
  const cache = new Map<string, Asset>();
  let cacheBytes = 0;
  bb.onDispose(async () => { cache.clear(); await Promise.all([...workers].map(worker => worker.terminate())); });

  /** Any failure that isn't shown goes to the log, and the player reads otherwise. */
  async function guard<T>(work: Promise<T>, otherwise: string): Promise<T> {
    try { return await work; }
    catch (error) {
      if (error instanceof ApiError) throw error;
      bb.log.warn(`${otherwise} ${describe(error)}`);
      throw shown(otherwise);
    }
  }

  /** Renders for the game's screen pixels per chat unit. */
  async function diagram(source: string, pixels: number): Promise<Asset> {
    if (source.length > 20000) throw shown('Diagram too large to render.');
    pixels = Number.isInteger(pixels) ? Math.min(Math.max(pixels, 1), 8) : 2;
    const key = pixels + '\n' + source;
    const cached = cache.get(key);
    if (cached) { cache.delete(key); cache.set(key, cached); return cached; }
    if (workers.size >= 2) throw shown('Diagram renderer busy. Click to retry.');
    return new Promise((accept, reject) => {
      const worker = new Worker(new URL('./dist/diagram/worker.mjs', import.meta.url), {
        workerData:{source, pixels}, resourceLimits:{maxOldGenerationSizeMb:128,stackSizeMb:4},
      });
      workers.add(worker);
      const timeout = setTimeout(() => { reject(shown('Diagram took too long to render.')); void worker.terminate(); }, 5000);
      worker.once('message', (result: Asset & {error?:string}) => {
        if (result.error) reject(new Error(result.error));
        else {
          cache.set(key, result); cacheBytes += result.base64.length;
          while (cache.size > 24 || cacheBytes > 32 * 1024 * 1024) {
            const oldest = cache.keys().next().value!; cacheBytes -= cache.get(oldest)!.base64.length; cache.delete(oldest);
          }
          accept(result);
        }
        void worker.terminate();
      });
      worker.once('error', reject);
      worker.once('exit', () => { clearTimeout(timeout); workers.delete(worker); reject(new Error('Diagram renderer stopped.')); });
    });
  }

  async function image(threadId: string, source: string): Promise<Asset> {
    if (/^https?:\/\//i.test(source)) {
      const response = await remote(source);
      return pack(response.bytes, response.mimeType);
    }
    source = decodeURIComponent(source);
    if (!isAbsolutePath(source) && /^[a-z][\w+.-]*:/i.test(source)) throw shown('Unsupported image link.');
    const thread = await bb.sdk.threads.get({threadId});
    // BB attachment paths are opaque. Let BB validate ownership before trying workspace paths.
    try {
      const attachment = await bb.sdk.projects.attachments.read({projectId:thread.projectId, path:source, signal:AbortSignal.timeout(8000)});
      return pack(attachment.bytes, attachment.mimeType);
    } catch { /* Not a BB attachment; resolve in this thread's workspace or storage below. */ }
    const storage = await bb.sdk.threads.storageLocation({threadId});
    source = hostPath(storage.storageRootPath, source);
    const absolute = isAbsolutePath(source) ? source : '';
    if (absolute && relativeInside(storage.storageRootPath, absolute) !== null) {
      const file = await bb.sdk.files.read({hostId:storage.hostId, rootPath:storage.storageRootPath, path:absolute, signal:AbortSignal.timeout(8000)});
      return pack(Buffer.from(file.content, file.contentEncoding === 'base64' ? 'base64' : 'utf8'), file.mimeType ?? mimeFor(source));
    }
    if (absolute) {
      const environment = thread.environmentId ? await bb.sdk.environments.get({environmentId:thread.environmentId}) : null;
      const relative = environment?.path ? relativeInside(environment.path, absolute) : null;
      if (relative === null) {
        // Like BB's own chat, show image files from anywhere on the agent's computer, such as its temp folder.
        const mimeType = mimeFor(absolute);
        if (!mimeType) throw shown('Unsupported image format.');
        const file = await bb.sdk.files.read({hostId:environment?.hostId ?? storage.hostId, path:absolute, signal:AbortSignal.timeout(8000)});
        return pack(Buffer.from(file.content, file.contentEncoding === 'base64' ? 'base64' : 'utf8'), mimeType);
      }
      // Project file APIs take relative paths; BB still validates the resolved file and symlinks.
      source = relative;
    }
    const args = {projectId:thread.projectId,path:source,signal:AbortSignal.timeout(8000)};
    const file = await bb.sdk.projects.fileContent(thread.environmentId ? {...args,environmentId:thread.environmentId} : args);
    return pack(Buffer.from(file.content, file.contentEncoding === 'base64' ? 'base64' : 'utf8'), file.mimeType);
  }

  async function open(threadId: string, target: string) {
    if (target.startsWith('@thread:')) return bb.sdk.threads.open({threadId:target.slice(8),file:null});
    const match = /^(.*?)(?::(\d+)(?::\d+)?|#L(\d+)(?:-L?\d+)?)?$/.exec(target)!;
    let path = decodeURIComponent(match[1]!);
    if (!path || (!isAbsolutePath(path) && /^[a-z][\w+.-]*:/i.test(path))) throw shown('Unsupported link.');
    const storage = await bb.sdk.threads.storageLocation({threadId});
    path = hostPath(storage.storageRootPath, path);
    const relative = relativeInside(storage.storageRootPath, path);
    const inStorage = relative !== null;
    let filePath = relative ?? path;
    if (!inStorage && isAbsolutePath(path)) {
      const thread = await bb.sdk.threads.get({threadId});
      const environment = thread.environmentId ? await bb.sdk.environments.get({environmentId:thread.environmentId}) : null;
      const workspaceRelative = environment?.path ? relativeInside(environment.path, path) : null;
      if (workspaceRelative === null) throw shown('That file is outside the agent\'s workspace.');
      filePath = workspaceRelative;
    }
    const opened = await bb.sdk.threads.open({threadId,file:{path:filePath,
      source:inStorage?'thread-storage':'workspace',lineNumber:match[2] || match[3] ? Math.max(1,Number(match[2] || match[3])) : null}});
    if (!opened.delivered) throw shown('No BB window is open.');
    return opened;
  }

  /**
   * Where an inline-vis directive's file is on this computer, so the player can show it on a screen. source is
   * `workspace:FILE` or `thread-storage:FILE`, with FILE relative as in the directive.
   */
  async function page(threadId: string, source: string): Promise<{path: string}> {
    const match = /^(workspace|thread-storage):(.+)$/.exec(source);
    const file = match?.[2]?.trim().replace(/\\/g, '/') ?? '';
    if (!match || isAbsolutePath(file) || /^[a-z]:/i.test(file) || file.split('/').includes('..'))
      throw new Error(`Visualization source ${source} isn't a relative workspace or thread-storage file.`);
    if (!/\.html?$/i.test(file)) throw shown('Screens only show HTML pages.');
    const { primaryHostId } = await bb.sdk.system.config();
    let root: string | null = null, hostId: string | null = null;
    if (match[1] === 'thread-storage') {
      const storage = await bb.sdk.threads.storageLocation({threadId});
      root = storage.storageRootPath; hostId = storage.hostId;
    } else {
      const thread = await bb.sdk.threads.get({threadId});
      const environment = thread.environmentId ? await bb.sdk.environments.get({environmentId:thread.environmentId}) : null;
      root = environment?.path ?? null; hostId = environment?.hostId ?? null;
    }
    if (!root || !isAbsolutePath(root)) throw new Error(`Thread ${threadId} has no local folder for ${source}.`);
    if (hostId !== primaryHostId) throw shown('Screens only show files on this computer.');
    return {path: pathStyle(root).join(root, file)};
  }

  return {
    diagram: (source: string, pixels: number) => guard(diagram(source, pixels), 'Could not render diagram.'),
    image: (threadId: string, source: string) => guard(image(threadId, source), 'Could not load image.'),
    open: (threadId: string, target: string) => guard(open(threadId, target), 'Could not open link.'),
    page: (threadId: string, source: string) => guard(page(threadId, source), 'Could not find that visualization.'),
  };
}

function pack(bytes: Uint8Array, mimeType: string): Asset {
  if (bytes.length === 0) throw shown('Image is empty.');
  if (bytes.length > LIMIT) throw shown('Image too large (5 MB max).');
  if (!/^image\/(png|jpeg|gif|webp)(?:;|$)/i.test(mimeType)) throw shown('Unsupported image format.');
  return {base64:Buffer.from(bytes).toString('base64'),mimeType};
}

function mimeFor(path: string): string {
  return /\.png$/i.test(path) ? 'image/png' : /\.jpe?g$/i.test(path) ? 'image/jpeg'
    : /\.gif$/i.test(path) ? 'image/gif' : /\.webp$/i.test(path) ? 'image/webp' : '';
}

async function remote(source: string): Promise<{bytes:Uint8Array;mimeType:string}> {
  let url = new URL(source);
  const signal = AbortSignal.timeout(10000);
  for (let redirect = 0; redirect < 4; redirect++) {
    if (!['http:','https:'].includes(url.protocol) || url.username || url.password) throw shown('Unsupported image link.');
    const host = url.hostname.replace(/^\[|\]$/g,'');
    const addresses = isIP(host) ? [{address:host}] : await lookup(host,{all:true});
    if (!addresses.length || addresses.some(({address}) => privateAddress(address)))
      throw shown('Local network images aren\'t shown.');
    // Connect to the checked address, preserving Host and TLS identity; do not resolve it again.
    const response = await new Promise<{bytes:Uint8Array;mimeType:string;location?:string}>((accept,reject) => {
      const request = (url.protocol === 'https:' ? httpsRequest : httpRequest)({
        protocol:url.protocol,hostname:addresses[0]!.address,servername:host,port:url.port || undefined,
        method:'GET',path:url.pathname+url.search,signal,
        headers:{Host:url.host,Accept:'image/png,image/jpeg,image/gif,image/webp'},
      }, incoming => {
        if (incoming.statusCode! >= 300 && incoming.statusCode! < 400 && incoming.headers.location) {
          incoming.destroy(); accept({bytes:new Uint8Array(),mimeType:'',location:incoming.headers.location}); return;
        }
        if (incoming.statusCode! < 200 || incoming.statusCode! >= 300) {
          incoming.destroy(); reject(new Error(`Image request for ${url} answered ${incoming.statusCode}.`)); return;
        }
        if (Number(incoming.headers['content-length'] ?? 0) > LIMIT) { incoming.destroy(); reject(shown('Image too large (5 MB max).')); return; }
        const chunks:Buffer[] = []; let size = 0;
        incoming.on('data',(chunk:Buffer) => {
          size += chunk.length;
          if (size > LIMIT) { incoming.destroy(); reject(shown('Image too large (5 MB max).')); }
          else chunks.push(chunk);
        });
        incoming.on('error',reject);
        incoming.on('end',() => accept({bytes:Buffer.concat(chunks),mimeType:incoming.headers['content-type'] ?? ''}));
      });
      request.on('error',reject); request.end();
    });
    if (response.location) { url = new URL(response.location,url); continue; }
    return response;
  }
  throw new Error(`Image request for ${source} redirected too many times.`);
}

function privateAddress(address: string): boolean {
  if (address.includes(':')) return /^(::|fc|fd|fe[89ab]|ff)/i.test(address) || address.includes('.');
  const [a,b] = address.split('.').map(Number);
  return a === 0 || a === 10 || a === 127 || a === 169 && b === 254 || a === 172 && b! >= 16 && b! <= 31
    || a === 192 && b === 168 || a! >= 224 || a === 100 && b! >= 64 && b! <= 127;
}
