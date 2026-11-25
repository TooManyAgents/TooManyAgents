import { parentPort, workerData } from 'node:worker_threads';
import { readFile } from 'node:fs/promises';
import { render } from 'pele';
import { Resvg, initWasm } from '@resvg/resvg-wasm';

// Neutral greys only. The image is transparent; the chat draws the same panel behind it as behind code.
const PALETTE = {
  '--pele-bg': '#141414', '--pele-fg': '#ececec', '--pele-muted': '#949494', '--pele-line': '#8c8c8c',
  '--pele-surface': '#262626', '--pele-surface-alt': '#1b1b1b', '--pele-border': '#7a7a7a', '--pele-accent': '#9a9a9a',
  '--pele-radius': '0', '--pele-font': 'Inter', '--pele-font-mono': 'Inter',
  '--pele-series-1': '#e8e8e8', '--pele-series-2': '#a8a8a8', '--pele-series-3': '#6e6e6e', '--pele-series-4': '#cfcfcf',
  '--pele-series-5': '#8a8a8a', '--pele-series-6': '#565656', '--pele-series-7': '#bdbdbd', '--pele-series-8': '#7a7a7a',
};
// While this thread's event loop has nothing to wait on, Node blocks it until every V8 background task in the process
// is done, and a background compile waiting for this thread to collect garbage then wedges every worker in BB. The
// timer keeps the loop waiting until chat-assets.ts terminates the worker.
setInterval(() => {}, 60_000);

// This worker accepts diagram text, never JavaScript, HTML, or arbitrary SVG.
try {
  const {source, pixels} = workerData;
  if (source.length > 20000 || source.split('\n').length > 300) throw new Error('Diagram exceeds 20,000 characters or 300 lines.');
  // build.mjs bundles this worker and places the WASM and fonts beside it.
  const fonts = await Promise.all(['inter.ttf', 'inter_semibold.ttf'].map(name => readFile(new URL(`./${name}`, import.meta.url))));
  const [regular, bold] = fonts.map(advances);
  // Chat is narrow: past maxWidth a left-to-right flow is laid out top-down. Edges are routed in right angles.
  // Links and images cannot be shown in a picture.
  let svg;
  try {
    svg = render(fitAxis(source), {fontFamily:'Inter', padding:16, maxWidth:480, outputLimit:2000000, links:false, images:false,
      measurer:{width: (text, size, style) => (style & 1 ? bold : regular)(text) * size}, config:{flowchart:{curve:'step'}}}).svg;
  } catch (error) {
    if (error.code === 'unsupported-diagram') throw new Error('This diagram type is not supported.');
    if (error.code === 'syntax' && error.line) throw new Error(`Diagram has a syntax error on line ${error.line}, column ${error.column}. Source is shown above.`);
    throw error;
  }
  if (!/<text\b/.test(svg)) throw new Error('No diagram content was recognized. Check the source above.');
  svg = blocky(resolveCss(svg));
  if (/="[^"]*(?:var|color-mix)\(/.test(svg) || svg.includes('<foreignObject') || svg.length > 2000000) throw new Error('Diagram is too complex to display.');

  await initWasm(await readFile(new URL('./resvg.wasm', import.meta.url)));
  // Size 16px labels like the chat's 9-unit text. The canvas is padded to whole
  // chat units (`columns` by `rows`), drawn at `density` texels each: the game's `pixels` per unit, or fewer when that would exceed the
  // texture limits, leaving the game to scale it up.
  const scale = 9 / 16;
  const [columns, rows] = size(svg).map(length => Math.ceil(length * scale));
  const density = Math.min(pixels, Math.floor(Math.min(4096 / columns, 4096 / rows, Math.sqrt(4000000 / (columns * rows)))));
  if (density < 1) throw new Error('Diagram is too large to display. Try splitting it up.');
  svg = svg.replace(/viewBox="0 0 [\d.]+ [\d.]+" width="[\d.]+" height="[\d.]+"/,
    `viewBox="0 0 ${columns / scale} ${rows / scale}" width="${columns / scale}" height="${rows / scale}"`);
  const zoom = scale * density;
  let renderer = new Resvg(svg, {fitTo:{mode:'zoom',value:zoom}, font:{fontBuffers:fonts, defaultFontFamily:'Inter', sansSerifFamily:'Inter'}});
  let rendered;
  try {
    rendered = renderer.render();
    const png = rendered.asPng();
    if (png.length > 5 * 1024 * 1024) throw new Error('Rendered diagram exceeds 5 MB.');
    parentPort.postMessage({base64:Buffer.from(png).toString('base64'), mimeType:'image/png', density});
  } finally { rendered?.free(); renderer.free(); }
} catch (error) { parentPort.postMessage({error: error instanceof Error ? error.message : String(error)}); }

/** A chart's stated y range is widened to fit its data, which would otherwise be drawn off the plot. */
function fitAxis(source) {
  const values = [...source.matchAll(/^\s*(?:bar|line)\b[^[\n]*\[([^\]]*)\]/gm)]
    .flatMap(match => match[1].split(',').map(Number)).filter(Number.isFinite);
  if (!values.length) return source;
  return source.replace(/^(\s*y-axis\b.*?)(-?[\d.]+)\s*-->\s*(-?[\d.]+)\s*$/m, (all, label, min, max) =>
    `${label}${Math.min(Number(min), ...values)} --> ${Math.max(Number(max), ...values)}`);
}

function size(svg) {
  const box = /viewBox="[\d.-]+ [\d.-]+ ([\d.]+) ([\d.]+)"/.exec(svg);
  return box ? [Number(box[1]), Number(box[2])] : [0, 0];
}

/** Text widths in ems from a TrueType font's own advances, so Pele sizes boxes for the font resvg draws. */
function advances(font) {
  const tables = {};
  for (let i = 0; i < font.readUInt16BE(4); i++) tables[font.toString('latin1', 12 + i * 16, 16 + i * 16)] = font.readUInt32BE(20 + i * 16);
  const em = font.readUInt16BE(tables.head + 18), metrics = font.readUInt16BE(tables.hhea + 34);
  // The Unicode BMP character map (format 4): runs of characters, each mapped to glyphs by an offset.
  let map = 0;
  for (let i = 0; i < font.readUInt16BE(tables.cmap + 2); i++) {
    const at = tables.cmap + font.readUInt32BE(tables.cmap + 8 + i * 8);
    if (font.readUInt16BE(at) === 4) map = at;
  }
  const runs = font.readUInt16BE(map + 6) / 2, ends = map + 14, starts = ends + runs * 2 + 2, deltas = starts + runs * 2, offsets = deltas + runs * 2;
  const glyph = code => {
    for (let i = 0; i < runs; i++) {
      if (code > font.readUInt16BE(ends + i * 2)) continue;
      const start = font.readUInt16BE(starts + i * 2), offset = font.readUInt16BE(offsets + i * 2);
      if (code < start) return 0;
      const mapped = offset ? font.readUInt16BE(offsets + i * 2 + offset + (code - start) * 2) : code;
      return mapped ? (mapped + font.readUInt16BE(deltas + i * 2)) & 0xffff : 0;
    }
    return 0;
  };
  return text => [...text].reduce((width, char) => width + font.readUInt16BE(tables.hmtx + Math.min(glyph(char.codePointAt(0)), metrics - 1) * 4), 0) / em;
}

/** resvg does not understand CSS custom properties or color-mix(). Resolve both to literal values in attributes, leaving label text alone. */
function resolveCss(svg) {
  const vars = {...PALETTE};
  const inner = /var\(\s*(--[\w-]+)\s*(?:,([^()]*))?\)/;
  const resolve = text => {
    for (let call; (call = inner.exec(text));)
      text = text.slice(0, call.index) + (vars[call[1]] ?? (call[2] ?? '').trim()) + text.slice(call.index + call[0].length);
    return text;
  };
  // Pele declares its own variables on the root element, each in terms of the palette.
  for (const [, name, value] of /^<svg[^>]*>/.exec(svg)[0].matchAll(/(--_[\w-]+):([^;"]+)/g)) vars[name] = resolve(value);
  // resvg does not read the root's style, so its text size, font and colour become attributes.
  const points = /font:(\d+)px/.exec(svg)?.[1] ?? 16;
  return svg.replace(/="[^"]*"/g, resolve)
    .replace(/color-mix\(in srgb,(#[\da-f]{6}) ([\d.]+)%,(#[\da-f]{6})\)/gi, (all, a, percent, b) => '#' + [1, 3, 5].map(i =>
      Math.round(parseInt(a.slice(i, i + 2), 16) * percent / 100 + parseInt(b.slice(i, i + 2), 16) * (1 - percent / 100)).toString(16).padStart(2, '0')).join(''))
    .replace(/^(<svg[^>]*?) style="[^"]*"/, `$1 font-size="${points}" font-family="Inter" color="${vars['--pele-fg']}"`);
}

/** Square corners, mitred joins and square chart dots, to sit with Minecraft's block-built interface. */
function blocky(svg) {
  return svg
    // Keep stadiums and circles, whose rounding means something; square off everything else.
    .replace(/<rect\b[^>]*>/g, tag => {
      const radius = Number(/\brx="([\d.]+)"/.exec(tag)?.[1] ?? 0);
      const height = Number(/\bheight="([\d.]+)"/.exec(tag)?.[1] ?? 0);
      return radius && radius < height / 2 - 0.5 ? tag.replace(/\brx="[\d.]+"/, 'rx="0"') : tag;
    })
    // Edges bend through their control points instead of curving: a rounded corner becomes a square one, an S a step.
    .replace(/(<g class="pele-edge[^>]*><path d=")([^"]*)"/g, (all, open, d) =>
      `${open}${d.replace(/[QC]([-\d., ]+)/g, (curve, points) => points.trim().split(' ').map(point => 'L' + point).join(''))}"`)
    .replace(/<g class="pele-series pele-line".*?<\/g>/g, series => series.replace(/<circle cx="([\d.]+)" cy="([\d.]+)" r="([\d.]+)"\/>/g,
      (all, cx, cy, r) => `<rect x="${cx - r}" y="${cy - r}" width="${2 * r}" height="${2 * r}"/>`))
    .replace(/stroke-linejoin(="|:\s*)round/g, 'stroke-linejoin$1miter')
    .replace(/stroke-linecap(="|:\s*)round/g, 'stroke-linecap$1square');
}
