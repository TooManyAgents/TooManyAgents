import type { Bot, Team as PublicTeam, ScoreBoard as PublicScoreBoard } from './api/index.js';
import type { createChatMessageClass } from './chat.js';
type ChatClass = ReturnType<typeof createChatMessageClass>;
type ChatValue = unknown;
type TeamRow = {
  team: string;
  name: ChatValue;
  friendlyFire: number;
  nameTagVisibility: string;
  collisionRule: string;
  formatting: number;
  prefix: ChatValue;
  suffix: ChatValue;
  members: string[];
};
type Snapshot = {
  revision: string;
  teams: TeamRow[];
  boards: { name: string; title: ChatValue; scores: { name: string; value: number }[] }[];
  positions: Record<number, string>;
};
export function installScoreboards(bot: Bot, ChatMessage: ChatClass) {
  const own = (object: object, key: PropertyKey) => Object.hasOwn(object, key);
  const dictionary = <T>(): Record<string, T> => Object.create(null);
  const colors = ['black','dark_blue','dark_green','dark_aqua','dark_red','dark_purple','gold','gray',
    'dark_gray','blue','green','aqua','red','light_purple','yellow','white','obfuscated','bold',
    'strikethrough','underlined','italic','reset'];
  function message(value: ChatValue) {
    if (value && typeof value === 'object' && own(value, 'type') && own(value, 'value'))
      return ChatMessage.fromNotch(value);
    if (typeof value === 'string') {
      try { return new ChatMessage(JSON.parse(value)); } catch { return new ChatMessage(value); }
    }
    return new ChatMessage(value ?? '');
  }
  const membersByTeam = new WeakMap<Team, Record<string, string>>(), itemsByBoard = new WeakMap<ScoreBoard, Record<string, PublicScoreBoard['items'][number]>>();
  class Team implements PublicTeam {
    declare team: string;
    declare name: InstanceType<ChatClass>;
    declare friendlyFire: number
    declare nameTagVisibility: string;
    declare collisionRule: string;
    declare color: string
    declare prefix: InstanceType<ChatClass>;
    declare suffix: InstanceType<ChatClass>
    constructor(team: string, name: ChatValue, friendlyFire: number, nameTagVisibility: string, collisionRule: string, formatting: number, prefix: ChatValue, suffix: ChatValue) {
      this.team = team;
      membersByTeam.set(this, dictionary());
      updateTeam(this, name, friendlyFire, nameTagVisibility, collisionRule, formatting, prefix, suffix);
    }
    get members() { return Object.keys(membersByTeam.get(this)!); }
  }
  class ScoreBoard implements PublicScoreBoard {
    declare name: string;
    declare title: string
    constructor(packet: { name: string; displayText: ChatValue }) { this.name = packet.name; setTitle(this, packet.displayText); itemsByBoard.set(this, dictionary()); }
    get items() { return Object.values(itemsByBoard.get(this)!).sort((a, b) => b.value - a.value); }
  }
  const scoreboards = dictionary<ScoreBoard>(), teams = dictionary<Team>();
  let teamMap = dictionary<Team>();
  const scoreboard: Bot['scoreboard'] = Object.create(null, {
    list: { get() { return this[0]; }, enumerable: true },
    sidebar: { get() { return this[1]; }, enumerable: true },
    belowName: { get() { return this[2]; }, enumerable: true },
  });
  const methods = { scoreboards, teams, scoreboard } satisfies Pick<Bot, 'scoreboards' | 'teams' | 'scoreboard'>;
  Object.assign(bot, methods);
  const teamKeys = new Map<string, string>(), titleKeys = new Map<string, string>();
  let revision: string | undefined;
  function update(value: Snapshot | undefined) {
    if (!value || revision === value.revision) return;
    revision = value.revision;
    const presentTeams = new Set(), presentBoards = new Set();
    for (const row of value.teams) {
      presentTeams.add(row.team);
      let team = teams[row.team];
      const { members, team: name, ...properties } = row;
      const key = JSON.stringify(properties);
      if (!team) team = teams[name] = new Team(name, row.name, row.friendlyFire, row.nameTagVisibility,
        row.collisionRule, row.formatting, row.prefix, row.suffix);
      else if (key !== teamKeys.get(name))
        updateTeam(team, row.name, row.friendlyFire, row.nameTagVisibility, row.collisionRule, row.formatting, row.prefix, row.suffix);
      teamKeys.set(name, key);
      const memberMap = dictionary<string>();
      for (const member of members) memberMap[member] = '';
      membersByTeam.set(team, memberMap);
    }
    for (const name of Object.keys(teams)) if (!presentTeams.has(name)) { delete teams[name]; teamKeys.delete(name); }
    teamMap = dictionary<Team>();
    for (const team of Object.values(teams)) for (const member of team.members) teamMap[member] = team;
    for (const row of value.boards) {
      presentBoards.add(row.name);
      let board = scoreboards[row.name];
      const title = JSON.stringify(row.title);
      if (!board) board = scoreboards[row.name] = new ScoreBoard({ name: row.name, displayText: row.title });
      else if (titleKeys.get(row.name) !== title) setTitle(board, row.title);
      titleKeys.set(row.name, title);
      const items = itemsByBoard.get(board)!, scores = new Set();
      for (const score of row.scores) {
        scores.add(score.name);
        if (items[score.name]?.value !== score.value) addScore(board, score.name, score.value);
      }
      for (const name of Object.keys(items)) if (!scores.has(name)) delete items[name];
    }
    for (const name of Object.keys(scoreboards)) if (!presentBoards.has(name)) { delete scoreboards[name]; titleKeys.delete(name); }
    for (let slot = 0; slot < 19; slot++) {
      const board = own(value.positions, slot) ? scoreboards[value.positions[slot]] : undefined;
      if (board) scoreboard[slot] = board; else delete scoreboard[slot];
    }
  }
  return { update, methods };

  function updateTeam(subject: Team, name: ChatValue, friendlyFire: number, nameTagVisibility: string, collisionRule: string, formatting: number, prefix: ChatValue, suffix: ChatValue) {
    Object.assign(subject, { name: message(name), friendlyFire, nameTagVisibility, collisionRule,
      color: colors[formatting] ?? 'reset', prefix: message(prefix), suffix: message(suffix) });
  }

  function memberDisplayName(subject: Team, member: string) {
    const result = subject.prefix.clone();
    result.append(new ChatMessage({ text: member, color: subject.color }), subject.suffix);
    return result;
  }

  function setTitle(subject: ScoreBoard, title: ChatValue) { subject.title = message(title).toString(); }

  function addScore(subject: ScoreBoard, name: string, value: number) {
    const item = { name, value, get displayName() { return own(teamMap, name)
      ? memberDisplayName(teamMap[name], name) : new ChatMessage(name); } };
    itemsByBoard.get(subject)![name] = item;
  }
}
