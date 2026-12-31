// Chat, messages and what the game displays: scoreboards, teams, boss bars, books. The agent stands at the origin,
// in Creative + commands, so it can run commands; the game's own answers to them are the oracles.
// Peaceful again after the wither's case: the wither stays until its oracle has run.
const resetDisplays = ['difficulty peaceful', 'scoreboard objectives remove confc', 'team remove confred', 'kill @e[tag=conf]'];
area({
  origin: [600, -60, 2000],
  mode: 'creative_commands',
  setup: ['fill ~-6 ~ ~-6 ~6 ~4 ~6 minecraft:air', ...resetDisplays],
});

test('chat says lines that come back as chat', ['bot.chat(text)', 'bot.event:chat', 'bot.event:message', 'bot.event:messagestr',
  'ChatMessage.toString'], async t => {
  const said = [], heard = [], plain = [];
  bot.on('chat', (username, message, translate) => said.push([username === bot.username, message, translate]));
  bot.on('message', (message, position, sender) => { if (position === 'chat') heard.push([message.toString(), sender === bot.entity.uuid]); });
  bot.on('messagestr', (message, position) => { if (position === 'chat') plain.push(message); });
  // A newline splits a line in two.
  bot.chat('conformance one\nconformance two');
  for (let tick = 0; tick < 40 && said.length < 2; tick++) await bot.waitForTicks(1);
  return { said, heard, plain };
});

test('command feedback comes back as system messages', ['bot.event:message', 'bot.once'], async t => {
  const system = nextEvent('message', { where: (message, position) => position === 'system' });
  let onceCount = 0;
  bot.once('message', () => onceCount++);
  const { feedback, results } = await bot.command('scoreboard objectives list');
  const [message, position, sender] = await system;
  // A command said in chat returns nothing, and its feedback comes as a system message too.
  let later = 0;
  bot.on('message', (message, position) => { if (position === 'system') later++; });
  bot.chat('/scoreboard objectives list');
  await bot.waitForTicks(10);
  t.oracle('scoreboard objectives list', results[0].result);
  return { same: message.toString() === feedback[0], position, sender, onceCount, chatFeedback: later };
});

test('awaitMessage matches text and a pattern, and times out', ['bot.awaitMessage'], async t => {
  const exact = bot.awaitMessage('<Conformance> conformance exact');
  bot.chat('conformance exact');
  const byPattern = bot.awaitMessage(/conformance (\d+)/);
  bot.chat('conformance 42');
  const timedOut = await bot.awaitMessage('never said', 200).then(() => null, error => error.name);
  return { exact: await exact, pattern: await byPattern, timedOut };
});

test('chat patterns match, parse, repeat and are removed', ['bot.addChatPattern', 'bot.addChatPatternSet', 'bot.removeChatPattern',
  'bot.chatPatterns', 'bot.event:chat:*', 'bot.removeAllListeners'], async t => {
  const got = { number: [], once: [], pair: [] };
  bot.on('chat:number', matches => got.number.push(matches));
  bot.on('chat:once', matches => got.once.push(matches));
  bot.on('chat:pair', matches => got.pair.push(matches));
  const number = bot.addChatPattern('number', /conformance n(\d+)/, { parse: true });
  bot.addChatPattern('once', /conformance n\d+/, { repeat: false });
  bot.addChatPatternSet('pair', [/conformance first/, /conformance second/], { parse: true });
  const registered = bot.chatPatterns.length;
  for (const line of ['conformance n1', 'conformance first', 'conformance second', 'conformance n2']) bot.chat(line);
  for (let tick = 0; tick < 40 && got.number.length < 2; tick++) await bot.waitForTicks(1);
  bot.removeChatPattern(number);
  bot.removeChatPattern('pair');
  const left = bot.chatPatterns.length;
  bot.removeAllListeners('chat:number');
  bot.chat('conformance n3');
  await bot.waitForTicks(10);
  return { number: got.number, once: got.once.length, pair: got.pair.length, registered, left };
});

test('a scoreboard objective reads back', ['bot.scoreboards', 'bot.scoreboard', 'ScoreBoard.name', 'ScoreBoard.title', 'ScoreBoard.items'],
  { setup: [...resetDisplays, 'scoreboard objectives add confc dummy {"text":"Conf Score"}', 'scoreboard players set Alice confc 5',
    'scoreboard players set Bob confc 9', 'scoreboard objectives setdisplay sidebar confc'] }, async t => {
    const board = bot.scoreboards.confc;
    const items = board.items.map(item => [item.name, item.value, item.displayName.toString()]);
    for (const [name, value] of items) t.oracle(`scoreboard players get ${name} ${board.name}`, value);
    return { name: board.name, title: board.title, items, sidebar: bot.scoreboard.sidebar?.name, slot1: bot.scoreboard[1]?.name };
  });

test('a team reads back', ['bot.teams', 'Team.team', 'Team.name', 'Team.members', 'Team.friendlyFire', 'Team.nameTagVisibility',
  'Team.collisionRule', 'Team.color', 'Team.prefix', 'Team.suffix'],
  { setup: [...resetDisplays, 'team add confred {"text":"Red Team"}', 'team modify confred color red', 'team modify confred prefix {"text":"[R] "}',
    'team modify confred friendlyFire false', 'team modify confred seeFriendlyInvisibles true',
    'team modify confred nametagVisibility hideForOtherTeams', 'team modify confred collisionRule never', 'team join confred Alice', 'team join confred Carol'] },
  async t => {
    const team = bot.teams.confred;
    t.oracle(`team list ${team.team}`, team.members.length);
    return { team: team.team, name: team.name.toString(), members: [...team.members].sort(), friendlyFire: team.friendlyFire,
      nameTagVisibility: team.nameTagVisibility, collisionRule: team.collisionRule, color: team.color,
      prefix: team.prefix.toString(), suffix: team.suffix.toString() };
  });

// Custom bars can't be shown to an agent (it isn't in the player list); a wither in view shows its own. A still wither
// doesn't update its bar, so this one is at full health.
test('a wither in view shows its boss bar', ['bot.bossBars', 'BossBar.entityUUID', 'BossBar.title', 'BossBar.health', 'BossBar.color',
  'BossBar.dividers', 'BossBar.shouldDarkenSky', 'BossBar.isDragonBar', 'BossBar.createFog'],
  { setup: [...resetDisplays, 'difficulty easy', 'summon minecraft:wither ~ ~ ~5 {Tags:["conf"],NoAI:1b}'] }, async t => {
    await bot.waitForTicks(2);
    const [bar] = bot.bossBars;
    const wither = bot.nearestEntity(e => e.name === 'wither');
    t.oracle(`data get entity ${wither.uuid} Health`, Math.round(bar.health * 300));
    return { bars: bot.bossBars.length, uuid: typeof bar.entityUUID, titled: String(bar.title).length > 0, health: bar.health,
      color: bar.color, dividers: bar.dividers, darkens: bar.shouldDarkenSky, dragon: bar.isDragonBar, fog: bar.createFog };
  });

test('tabComplete completes a command', ['bot.tabComplete'], { setup: resetDisplays }, async t => {
  const modes = (await bot.tabComplete('/gamemode ')).map(m => m.match);
  const objectives = (await bot.tabComplete('/scoreboard objectives a')).map(m => m.match);
  return { modes: ['creative', 'survival'].map(mode => modes.includes(mode)), objectives: objectives.includes('add') };
});

test('the tab list header and footer are blank', ['bot.tablist', 'bot.tablist.header', 'bot.tablist.footer'], async t => {
  // No command sets them: this is only their shape.
  return { header: bot.tablist.header.toString(), footer: bot.tablist.footer.toString() };
});

test('players lists the owner, with its entity in view', ['bot.players', 'bot.players[].username', 'bot.players[].uuid',
  'bot.players[].displayName', 'bot.players[].entity', 'bot.owner', 'Entity.username'],
  { setup: ['tp @p ~4 ~ ~4'] }, async t => {
    await bot.waitForTicks(5);
    const player = bot.players[bot.owner];
    t.oracle(`execute as ${player.uuid} if entity @s[type=minecraft:player,name=${player.username}]`);
    t.oracle(`execute as ${player.entity.uuid} positioned ~4 ~ ~4 if entity @s[distance=..1]`);
    return { names: Object.keys(bot.players).length, owner: player.username === bot.owner, displayName: player.displayName.toString() === player.username,
      entity: player.entity.username === player.username, type: player.entity.type };
  });

test('writeBook fills a book and signBook signs one', ['bot.writeBook', 'bot.signBook'], async t => {
  bot.setQuickBarSlot(0);
  await bot.creative.clearInventory();
  await bot.creative.setInventorySlot(36, new Item('writable_book', 1));
  await bot.creative.setInventorySlot(37, new Item('writable_book', 1));
  await bot.waitForTicks(1);
  await bot.writeBook(36, ['Page one', 'Page two']);
  await bot.signBook(37, ['Signed page'], 'ignored', 'Conformance Title');
  await bot.waitForTicks(2);
  const books = `data get entity ${bot.entity.uuid} NeoForgeData.too_many_agents_hands.inventory`;
  t.oracle(`execute if data entity ${bot.entity.uuid} NeoForgeData.too_many_agents_hands.inventory[{id:"minecraft:writable_book",components:{"minecraft:writable_book_content":{pages:[{raw:"Page one"},{raw:"Page two"}]}}}]`);
  t.oracle(`execute if data entity ${bot.entity.uuid} NeoForgeData.too_many_agents_hands.inventory[{id:"minecraft:written_book",components:{"minecraft:written_book_content":{title:{raw:"Conformance Title"},author:"${bot.username}"}}}]`);
  return { kinds: bot.inventory.items().map(item => item.name).sort() };
});

test('ChatMessage and MessageBuilder read and build rich text', ['ChatMessage', 'ChatMessage.toString', 'ChatMessage.toMotd',
  'MessageBuilder', 'MessageBuilder.fromString', 'MessageBuilder.toString'], async t => {
  const message = new ChatMessage({ text: 'Red', color: 'red', extra: [{ text: ' bold', bold: true }] });
  const built = MessageBuilder.fromString('&aGreen &lbold', { colorSeparator: '&' });
  return { plain: message.toString(), motd: message.toMotd(), built: JSON.parse(built.toString()), empty: new MessageBuilder().toString(),
    none: MessageBuilder.fromString('') };
});

test('a sign too long to write is an error event', ['bot.event:error'], { setup: ['setblock ~1 ~ ~ minecraft:oak_sign'] }, async t => {
  const error = nextEvent('error');
  bot.updateSign(bot.blockAt(at(1, 0, 0)), 'x'.repeat(46));
  const [failure] = await error;
  t.oracle('execute unless data block ~1 ~ ~ front_text.messages[{text:"xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"}]');
  return { message: failure.message };
});
