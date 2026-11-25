import { build } from 'esbuild';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { copyFile, readFile, rm, mkdir, writeFile } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
const require = createRequire(import.meta.url);
const outdir = fileURLToPath(new URL('../dist/diagram/', import.meta.url));
await rm(outdir, { recursive: true, force: true });
await mkdir(outdir, { recursive: true });
await build({
  entryPoints: [fileURLToPath(new URL('./worker.mjs', import.meta.url))],
  outfile: join(outdir, 'worker.mjs'),
  bundle: true, platform: 'node', format: 'esm', target: 'node20', legalComments: 'eof', logLevel: 'warning',
});
await copyFile(join(dirname(require.resolve('@resvg/resvg-wasm')), 'index_bg.wasm'), join(outdir, 'resvg.wasm'));
for (const name of ['inter.ttf', 'inter_semibold.ttf', 'inter_ofl.txt'])
  await copyFile(new URL(`./assets/${name}`, import.meta.url), join(outdir, name));
// Bundled packages keep their notices and say where their source is, as MPL requires.
// resvg-wasm declares MPL-2.0 without shipping a license file.
const notices = [];
for (const name of ['pele', '@resvg/resvg-wasm']) {
  const root = new URL(`../node_modules/${name}/`, import.meta.url);
  const metadata = JSON.parse(await readFile(new URL('package.json', root), 'utf8'));
  const source = String(metadata.repository?.url ?? metadata.repository ?? metadata.homepage).replace(/^git\+/, '').replace(/^git@([^:]+):/, 'https://$1/').replace(/\.git$/, '');
  const file = ['LICENSE', 'LICENSE.md'].find(file => existsSync(new URL(file, root)));
  const text = file ? await readFile(new URL(file, root), 'utf8') : metadata.license;
  notices.push(`${name} ${metadata.version} (${metadata.license})\nSource: ${source}\n\n${text}`);
}
await writeFile(join(outdir, 'LICENSES.txt'), notices.join('\n\n---\n\n'));
