import { build } from 'esbuild';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
import { fileURLToPath } from 'node:url';
import { readFile, writeFile } from 'node:fs/promises';
import { decodeItemTransport, encodeItemTransport } from './item-transport.mjs';
import { writeSkillDocs } from './skill-docs.mjs';

// The guest gets the game's own tables when its worker starts, not from the build. Give it no Node module loader.
// The skill documents api/; keep it in step with every build.
writeSkillDocs();
const licenses = [];
for (const name of ['minecraft-data', 'vec3', 'events', 'prismarine-chunk', 'smart-buffer', 'buffer', 'base64-js', 'ieee754']) {
  const root = new URL(`../node_modules/${name}/`, import.meta.url);
  const metadata = JSON.parse(await readFile(new URL('package.json', root), 'utf8'));
  let license;
  try { license = await readFile(new URL('LICENSE', root), 'utf8'); }
  catch (error) {
    if (error.code !== 'ENOENT') throw error;
    // Some upstream npm packages supply only the license declaration. Retain
    // their actual metadata/README rather than inventing a copyright notice.
    license = JSON.stringify(metadata, null, 2) + '\n\n' + await readFile(new URL('README.md', root), 'utf8');
    if (name === 'minecraft-data') license += '\n\n' + await readFile(new URL('minecraft-data/README.md', root), 'utf8');
  }
  licenses.push(`${name} ${metadata.version}\n${metadata.repository?.url ?? ''}\n\n${license}`);
}
await build({
  entryPoints: [fileURLToPath(new URL('./bot.ts', import.meta.url))],
  outfile: fileURLToPath(new URL('../dist/scripting/bot.js', import.meta.url)),
  bundle: true, platform: 'browser', format: 'iife', globalName: 'MinecraftBot', target: 'es2022',
  legalComments: 'eof', keepNames: true,
  alias: { buffer: require.resolve('buffer/') },
  inject: [fileURLToPath(new URL('./buffer-inject.ts', import.meta.url))],
  plugins: [{ name: 'minecraft-host-modules', setup(build) {
    build.onResolve({ filter: /^minecraft-item-transport$/ }, () => ({ path: 'revive', namespace: 'minecraft-item-transport' }));
    build.onLoad({ filter: /.*/, namespace: 'minecraft-item-transport' }, () => ({ contents: `export const decodeItemTransport = ${decodeItemTransport.toString()}; export const encodeItemTransport = ${encodeItemTransport.toString()};`, loader: 'js' }));
    build.onResolve({ filter: /^(node:)?perf_hooks$/ }, () => ({ path: 'clock', namespace: 'minecraft-clock' }));
    build.onLoad({ filter: /.*/, namespace: 'minecraft-clock' }, () => ({ contents: 'const now = __mcNow; export const performance = { now };', loader: 'js' }));
  } }],
});
await writeFile(new URL('../dist/scripting/licenses.txt', import.meta.url), licenses.join('\n\n-----\n\n'));
