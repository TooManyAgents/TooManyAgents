import ts from 'typescript';
import { readFileSync, realpathSync, writeFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

// Writes the declarations in api/ into the tma-scripting skill: members tagged @core
// into SKILL.md, the rest into the reference file for their area. Each generated
// block sits between <!-- api --> markers next to hand-written notes.
const api = new URL('./api/', import.meta.url);
const skill = new URL('../skills/tma-scripting/', import.meta.url);
export const areas = [
  ['body.ts', 'Character and world', 'references/world.md'],
  ['movement.ts', 'Movement', 'references/movement.md'],
  ['blocks.ts', 'Blocks', 'references/building.md'],
  ['building.ts', 'Building from plans', 'references/building.md'],
  ['inventory.ts', 'Inventory and containers', 'references/inventory.md'],
  ['workstations.ts', 'Workstations', 'references/workstations.md'],
  ['crafting.ts', 'Crafting', 'references/workstations.md'],
  ['entities.ts', 'Entities and items in hand', 'references/entities.md'],
  ['chat.ts', 'Chat and events', 'references/events.md'],
  ['creative.ts', 'Creative', 'references/creative.md'],
  ['packs.ts', 'Packs', 'references/packs.md'],
  ['resourcepacks.ts', 'Resource packs and assets', 'references/resourcepacks.md'],
  ['files.ts', 'Files', 'references/world.md'],
];

export { ts };
export const parse = file => ts.createSourceFile(file, readFileSync(new URL(file, api), 'utf8'), ts.ScriptTarget.ES2022, true);

/** Every interface and type alias in the areas, in order: the skill docs and tools/conformance both read the API this way. */
export function* declarations() {
  for (const [file, label, reference] of areas) {
    const source = parse(file);
    for (const statement of source.statements)
      if (ts.isTypeAliasDeclaration(statement) || ts.isInterfaceDeclaration(statement)) yield { file, label, reference, source, statement };
  }
}

// A single-line JSDoc becomes a trailing comment, which reads faster in a long listing.
function render(node, source) {
  const text = source.text.slice(node.getStart(source, true), node.end).replace(/ ?@core/g, '').replace(/\/\*\*\s*\*\/\n\s*/g, '');
  return text.replace(/^( *)\/\*\* (.*?) \*\/\n\s*(.*)$/gm, (_, indent, doc, line) => `${indent}${line}   // ${doc}`);
}
const isCore = (node, source) => /@core\b/.test(source.text.slice(node.pos, node.getStart(source)));

export function writeSkillDocs() {
  const blocks = new Map([['SKILL.md', { bot: [], types: [] }]]);
  for (const { label, reference, source, statement } of declarations()) {
    if (!blocks.has(reference)) blocks.set(reference, { bot: [], types: [] });
    if (ts.isTypeAliasDeclaration(statement)) {
      blocks.get(isCore(statement, source) ? 'SKILL.md' : reference).types.push(render(statement, source).replace(/^export /, ''));
      continue;
    }
    const bot = statement.name.text.endsWith('API');
    const name = bot ? 'Bot' : statement.name.text;
    const heritage = statement.heritageClauses ? ' ' + statement.heritageClauses.map(clause => clause.getText(source)).join(' ') : '';
    for (const core of [true, false]) {
      const members = statement.members.filter(member => isCore(member, source) === core && !member.name?.getText(source).startsWith('_'));
      if (!members.length) continue;
      const block = blocks.get(core ? 'SKILL.md' : reference);
      const body = members.map(member => '  ' + render(member, source)).join('\n');
      if (bot) block.bot.push(`  // ${label}\n${body}`);
      else block.types.push(`interface ${name}${heritage} {\n${body}\n}`);
    }
  }
  for (const [path, { bot, types }] of blocks) {
    const parts = path === 'SKILL.md' ? [[
      'declare const bot: Bot;',
      'declare const fs: Files;   // relative paths start in your working folder; nothing outside it and your extra folders is reachable',
      'declare const args: Record<string, unknown>;   // minecraft_run\'s args; empty in an idle script',
    ].join('\n')] : [];
    if (bot.length) parts.push(`interface Bot {\n${bot.join('\n\n')}\n}`);
    parts.push(...types);
    if (path === 'SKILL.md') parts.push('// Vec3 is the standard vec3 library: x, y, z, offset, plus, minus, distanceTo, floored, equals, clone.');
    const url = new URL(path, skill);
    const page = readFileSync(url, 'utf8');
    const marked = /(<!-- api -->\n)[\s\S]*?(<!-- \/api -->)/;
    if (!marked.test(page)) throw new Error(`${path} has no <!-- api --> block`);
    const next = page.replace(marked, (_, open, close) => `${open}\`\`\`ts\n${parts.join('\n\n')}\n\`\`\`\n${close}`);
    if (next !== page) writeFileSync(url, next);
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) writeSkillDocs();
