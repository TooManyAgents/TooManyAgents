// Prints the public scripting API as JSON { ids, schema }, read from the declarations the tma-scripting skill is
// generated from (bb-plugin/scripting/api/*.ts), plus the physical tools and their options in surface/tools.json.
//
// Ids: bot.<member> for the Bot interfaces, Type.<member> for other types, Type.member.sub for members of an inline
// object type (Type.member[].sub inside a Record), Type.event:<name> for listener events, member(params) for each
// overload of a method declared more than once, globals by their own name, tool:<name> and tool:<name>.<option>.
//
// schema tells prelude.js which type each member returns, so it can see which ids a case touches:
// { owner: { x: parent type, m: { member: type }, o: { method: [param names per overload] }, e: { event: [listener arg types] },
//   c: what calling it returns, for a callable inline type } }
// where a type is an owner name, '*owner' for an array or record of them, or '' when untracked.
import { readFileSync } from 'node:fs';
import { ts, parse, declarations } from '../../bb-plugin/scripting/skill-docs.mjs';

const ids = [];
const schema = {};
const owners = new Set(['Bot']);
for (const { statement } of declarations()) owners.add(statement.name.text);
const own = owner => (schema[owner] ??= { m: {}, o: {}, e: {} });
const text = (node, source) => node.name?.getText(source);

// Object members of an inline type: { a; b } or Record<string, { a; b }>, and the object parts of an intersection.
function objectMembers(type) {
  if (!type) return [];
  if (ts.isTypeLiteralNode(type)) return [['', type.members]];
  if (ts.isParenthesizedTypeNode(type)) return objectMembers(type.type);
  if (ts.isIntersectionTypeNode(type)) return type.types.flatMap(objectMembers);
  if (ts.isTypeReferenceNode(type) && type.typeName.getText() === 'Record' && type.typeArguments?.length === 2)
    return objectMembers(type.typeArguments[1]).map(([path, members]) => ['[]' + path, members]);
  return [];
}

// The tracked type a member gives: a named API type, an inline object type at nested, or an array or record of either.
function typeOf(type, nested) {
  if (!type) return '';
  if (ts.isParenthesizedTypeNode(type)) return typeOf(type.type, nested);
  if (ts.isUnionTypeNode(type)) return type.types.map(t => typeOf(t, nested)).find(Boolean) ?? '';
  if (ts.isArrayTypeNode(type)) { const inner = typeOf(type.elementType); return inner ? '*' + inner : ''; }
  if (ts.isTypeLiteralNode(type) || ts.isIntersectionTypeNode(type)) return nested ?? '';
  if (!ts.isTypeReferenceNode(type)) return '';
  const name = type.typeName.getText();
  if (name === 'Promise') return typeOf(type.typeArguments?.[0], nested);
  if (name === 'Record') { const inner = typeOf(type.typeArguments?.[1], nested && nested + '[]'); return inner ? '*' + inner : ''; }
  if (name === 'Bot') return 'bot';
  return owners.has(name) ? name : '';
}

// The event names a listener's first parameter accepts: string literals, and chat:* for a template.
function events(type) {
  if (ts.isUnionTypeNode(type)) return type.types.flatMap(events);
  if (ts.isLiteralTypeNode(type) && ts.isStringLiteral(type.literal)) return [type.literal.text];
  if (ts.isTemplateLiteralTypeNode(type)) return [type.head.text + '*'];
  return [];
}

function addMembers(owner, members, source) {
  const entry = own(owner);
  const methods = members.filter(ts.isMethodSignature).map(member => text(member, source));
  // An inline type that can be called, as bot.schematic is: what a call returns.
  const call = members.find(ts.isCallSignatureDeclaration);
  if (call) entry.c = typeOf(call.type);
  for (const member of members) {
    const key = text(member, source);
    if (!key || key.startsWith('_')) continue;
    const prefix = owner === '' ? '' : owner + '.';
    if (ts.isMethodSignature(member) && (key === 'on' || key === 'once') && member.parameters[0]?.type) {
      for (const event of events(member.parameters[0].type)) {
        ids.push(`${prefix}event:${event}`);
        const listener = member.parameters[1]?.type;
        entry.e[event] = listener && ts.isFunctionTypeNode(listener) ? listener.parameters.map(p => typeOf(p.type)) : [];
      }
    }
    if (ts.isMethodSignature(member) && key !== 'on' && methods.filter(name => name === key).length > 1) {
      const params = member.parameters.map(parameter => parameter.name.getText(source));
      ids.push(`${prefix}${key}(${params.join(', ')})`);
      (entry.o[key] ??= []).push(params);
      entry.m[key] ||= typeOf(member.type);
      continue;
    }
    ids.push(prefix + key);
    const nested = prefix + key;
    entry.m[key] ||= ts.isMethodSignature(member) ? typeOf(member.type) : typeOf(member.type, nested);
    if (ts.isPropertySignature(member))
      for (const [path, inner] of objectMembers(member.type)) addMembers(nested + path, inner, source);
  }
}

for (const { source, statement } of declarations()) {
  if (ts.isInterfaceDeclaration(statement)) {
    const owner = statement.name.text.endsWith('API') ? 'bot' : statement.name.text;
    const parent = statement.heritageClauses?.[0]?.types[0]?.expression.getText(source);
    if (parent) own(owner).x = parent;
    addMembers(owner, statement.members, source);
  } else for (const [, members] of objectMembers(statement.type)) addMembers(statement.name.text, members, source);
}
// One overloaded id stands for each overload, so the plain name is not an id of its own.
for (const entry of Object.values(schema)) for (const key of Object.keys(entry.o)) entry.m[key] ??= '';

// Globals other than bot, which is the Bot interfaces above.
const index = parse('index.ts');
const globals = index.statements.find(s => ts.isInterfaceDeclaration(s) && s.name.text === 'ScriptGlobals');
for (const member of globals.members) {
  const key = text(member, index);
  if (key === 'bot') continue;
  ids.push(key);
  if (member.type && ts.isTypeLiteralNode(member.type))
    for (const inner of member.type.members) if (inner.name) ids.push(`${key}.${text(inner, index)}`);
}

const tools = JSON.parse(readFileSync(new URL('../../bb-plugin/surface/tools.json', import.meta.url), 'utf8'));
for (const tool of tools) {
  ids.push(`tool:${tool.name}`);
  for (const option of Object.keys(tool.inputSchema.properties ?? {})) ids.push(`tool:${tool.name}.${option}`);
}

const seen = new Set();
console.log(JSON.stringify({ ids: ids.filter(id => !seen.has(id) && seen.add(id)), schema }));
