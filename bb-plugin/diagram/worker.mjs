import { parentPort, workerData } from 'node:worker_threads';
import { readFile } from 'node:fs/promises';
import { renderMermaidSVG } from 'beautiful-mermaid';
import { Resvg, initWasm } from '@resvg/resvg-wasm';

// Neutral greys only. The image is transparent; the chat draws the same panel behind it as behind code.
const PALETTE = {
  '--bg': '#141414', '--fg': '#ececec',
  '--_text': '#ececec', '--_text-sec': '#bdbdbd', '--_text-muted': '#949494', '--_text-faint': '#6a6a6a',
  '--_line': '#8c8c8c', '--_arrow': '#d4d4d4',
  '--_node-fill': '#262626', '--_node-stroke': '#7a7a7a', '--_inner-stroke': '#474747',
  '--_group-fill': '#1b1b1b', '--_group-hdr': '#282828', '--_key-badge': '#3a3a3a',
  '--accent': '#9a9a9a', '--xychart-color-1': '#e8e8e8', '--xychart-color-2': '#a8a8a8', '--xychart-color-3': '#6e6e6e',
};

// While this thread's event loop has nothing to wait on, Node blocks it until every V8 background task in the process
// is done, and a background compile waiting for this thread to collect garbage then wedges every worker in BB. The
// timer keeps the loop waiting until chat-assets.ts terminates the worker.
setInterval(() => {}, 60_000);

// This worker accepts diagram text, never JavaScript, HTML, or arbitrary SVG.
try {
  const {source, pixels} = workerData;
  const first = source.split('\n').map(line => line.trim()).find(line => line && !line.startsWith('%%')) ?? '';
  if (!/^(graph|flowchart|sequenceDiagram|stateDiagram(?:-v2)?|classDiagram|erDiagram|xychart-beta)\b/.test(first))
    throw new Error('This diagram type is not supported. Use flowchart, sequence, state, class, ER, or XY.');
  if (source.length > 20000 || source.split('\n').length > 300) throw new Error('Diagram exceeds 20,000 characters or 300 lines.');
  if (!/^(sequenceDiagram|erDiagram)\b/.test(first)) {
    const syntax = source.replace(/%%[^\n]*/g,'').replace(/"(?:\\.|[^"\\])*"/g,'""');
    const stack = [];
    for (const char of syntax) {
      if ('([{'.includes(char)) stack.push(char);
      // A stray ] closes an asymmetric node such as A>label].
      else if (')]}'.includes(char) && (stack.length || char !== ']') && stack.pop() !== {'}':'{',']':'[',')':'('}[char])
        throw new Error('Diagram contains unmatched brackets. Source is shown above.');
    }
    if (stack.length) throw new Error('Diagram contains unclosed brackets. Source is shown above.');
  }
  const render = text => renderMermaidSVG(fitAxis(text),{bg:PALETTE['--bg'], fg:PALETTE['--fg'], font:'Inter', transparent:true, padding:16});
  let svg = render(source);
  // Chat is narrow. A long left-to-right chain reads better top-down than shrunk or scrolled.
  const horizontal = /^(graph|flowchart)\s+(LR|RL)\b/.test(first) || /^\s*direction\s+(LR|RL)\s*$/m.test(source);
  const [width, height] = size(svg);
  if (horizontal && width > 480 && width > 2.5 * height) {
    const vertical = render(source.replace(/^(\s*(?:graph|flowchart)\s+)(LR|RL)\b/m, '$1TD').replace(/^(\s*direction\s+)(LR|RL)\s*$/m, '$1TB'));
    if (size(vertical)[0] < width) svg = vertical;
  }
  if (!/<text\b/.test(svg)) throw new Error('No diagram content was recognized. Check the source above.');
  svg = blocky(resolveCss(svg));
  if (svg.includes('var(') || svg.includes('color-mix(') || svg.length > 2000000) throw new Error('Diagram is too complex to display.');

  // build.mjs bundles this worker and places the WASM and fonts beside it.
  await initWasm(await readFile(new URL('./resvg.wasm', import.meta.url)));
  const fonts = await Promise.all(['inter.ttf', 'inter_semibold.ttf'].map(name => readFile(new URL(`./${name}`, import.meta.url))));
  // Size labels like the chat's 9-unit text: 13px node labels, or 14px chart labels. The canvas is padded to whole
  // chat units (`columns` by `rows`), drawn at `density` texels each: the game's `pixels` per unit, or fewer when that would exceed the
  // texture limits, leaving the game to scale it up.
  const scale = first.startsWith('xychart') ? 9 / 14 : 9 / 13;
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

/** resvg understands plain CSS but not custom properties or color-mix(). Resolve both to literal colours. */
function resolveCss(svg) {
  const vars = {};
  for (const [, name, value] of svg.matchAll(/(--[\w-]+)\s*:\s*([^;]+);/g)) vars[name] = value.trim();
  Object.assign(vars, PALETTE);
  svg = svg
    .replace(/\s*@import[^;]*;/g, '')
    .replace(/text\s*\{\s*font-family:[^}]*\}/g, 'text { font-family: Inter; }')
    .replace(/svg\s*\{[^}]*\}/g, '')
    .replace(/ style="--bg:[^"]*"/, '');
  let result = '', from = 0;
  for (const call of svg.matchAll(/\b(?:var|color-mix)\(/g)) {
    if (call.index < from) continue;
    let depth = 0, end = call.index + call[0].length - 1;
    for (; end < svg.length; end++) if (svg[end] === '(') depth++; else if (svg[end] === ')' && --depth === 0) break;
    result += svg.slice(from, call.index) + evaluate(svg.slice(call.index, end + 1), vars);
    from = end + 1;
  }
  return result + svg.slice(from);
}

function evaluate(expression, vars, depth = 0) {
  expression = expression.trim();
  if (depth > 12) return expression;
  const call = /^(var|color-mix)\((.*)\)$/s.exec(expression);
  if (!call) return expression;
  const args = split(call[2]);
  if (call[1] === 'var') {
    const value = vars[args[0].trim()] ?? args.slice(1).join(',');
    return evaluate(value, vars, depth + 1);
  }
  // color-mix(in srgb, A p%, B [q%])
  const [a, b] = args.slice(1).map(part => {
    const percent = /\s+([\d.]+)%\s*$/.exec(part);
    return {color: rgba(evaluate(percent ? part.slice(0, percent.index) : part, vars, depth + 1)), weight: percent ? Number(percent[1]) / 100 : null};
  });
  const wa = a.weight ?? (b.weight == null ? 0.5 : 1 - b.weight);
  const mixed = a.color.map((channel, i) => Math.round(channel * wa + b.color[i] * (1 - wa)));
  return '#' + mixed.map(channel => channel.toString(16).padStart(2, '0')).join('');
}

function split(text) {
  const parts = [];
  let depth = 0, start = 0;
  for (let i = 0; i < text.length; i++) {
    if (text[i] === '(') depth++;
    else if (text[i] === ')') depth--;
    else if (text[i] === ',' && depth === 0) { parts.push(text.slice(start, i)); start = i + 1; }
  }
  parts.push(text.slice(start));
  return parts;
}

function rgba(color) {
  if (color === 'transparent') return [0, 0, 0, 0];
  const hex = /^#([\da-f]{6})([\da-f]{2})?$/i.exec(color.trim());
  if (!hex) return [0, 0, 0, 255];
  return [0, 2, 4].map(i => parseInt(hex[1].slice(i, i + 2), 16)).concat(hex[2] ? parseInt(hex[2], 16) : 255);
}

/** Square corners, mitred joins and straight chart lines, to sit with Minecraft's block-built interface. */
function blocky(svg) {
  const forward = new Set([...svg.matchAll(/<marker id="([^"]+)" markerWidth="([\d.]+)"[^>]*? refX="([\d.]+)"[^>]*orient="auto-start-reverse"/g)]
    .filter(([, , width, refX]) => Number(refX) > width / 2).map(match => match[1]));
  return svg
    // Keep stadiums and circles, whose rounding means something; square off everything else.
    .replace(/<rect\b[^>]*>/g, tag => {
      const radius = Number(/\brx="([\d.]+)"/.exec(tag)?.[1] ?? 0);
      const height = Number(/\bheight="([\d.]+)"/.exec(tag)?.[1] ?? 0);
      return radius && radius < height / 2 - 0.5 ? tag.replace(/\brx="[\d.]+"/, 'rx="0"').replace(/\bry="[\d.]+"/, 'ry="0"') : tag;
    })
    // Rounded chart bars become rectangles.
    .replace(/<path d="([^"]*)" class="(xychart-bar[^"]*)"/g, (all, d, cls) => {
      const numbers = d.match(/-?[\d.]+/g).map(Number);
      const xs = numbers.filter((_, i) => i % 2 === 0), ys = numbers.filter((_, i) => i % 2 === 1);
      const x = Math.min(...xs), y = Math.min(...ys);
      return `<rect x="${x}" y="${y}" width="${Math.max(...xs) - x}" height="${Math.max(...ys) - y}" class="${cls}"`;
    })
    // Smoothed chart lines become straight segments between data points.
    .replace(/<path d="M([^"]*)" class="(xychart-line[^"]*)"/g, (all, d, cls) => {
      const points = d.split(/\s*C\s*/).map(segment => segment.trim().split(/\s+/).pop());
      return `<polyline points="${points.join(' ')}" class="${cls}"`;
    })
    // Restyle the converted chart marks: dots are now squares and lines polylines.
    .replace(/path\.(xychart-color-\d+)/g, 'path.$1, polyline.$1').replace(/circle\.(xychart-color-\d+)/g, '.xychart-dot.$1')
    .replace(/<circle cx="([\d.]+)" cy="([\d.]+)" r="([\d.]+)" class="(xychart-(?:dot|grid)[^"]*)"/g,
      (all, cx, cy, r, cls) => `<rect x="${cx - r}" y="${cy - r}" width="${2 * r}" height="${2 * r}" class="${cls}"`)
    // resvg ignores orient="auto-start-reverse". A start marker must point back at its node:
    // shapes drawn pointing forward (tip at the far end) get a mirrored twin for marker-start.
    .replace(/<marker id="([^"]+)" markerWidth="([\d.]+)"([^>]*?) refX="([\d.]+)"([^>]*?) orient="auto-start-reverse">([\s\S]*?)<\/marker>/g,
      (all, id, width, before, refX, after, body) => `<marker id="${id}" markerWidth="${width}"${before} refX="${refX}"${after} orient="auto">${body}</marker>`
        + (forward.has(id) ? `<marker id="${id}-start" markerWidth="${width}"${before} refX="${width - refX}"${after} orient="auto">`
          + `<g transform="translate(${width},0) scale(-1,1)">${body}</g></marker>` : ''))
    .replace(/marker-start="url\(#([^)]+)\)"/g, (all, id) => forward.has(id) ? `marker-start="url(#${id}-start)"` : all)
    .replace(/stroke-linejoin(="|:\s*)round/g, 'stroke-linejoin$1miter')
    .replace(/stroke-linecap(="|:\s*)round/g, 'stroke-linecap$1square');
}
