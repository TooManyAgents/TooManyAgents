#!/usr/bin/env python3
"""One-off storage ownership check on a disposable guarded development world."""
import argparse
import json
import shutil
import subprocess
import time
from pathlib import Path
from game_client import GameClient, fixture_directory
import screens_acceptance as native
from screens_tools_acceptance import success
from station_scripting_acceptance import run_script

GAME = fixture_directory()
ROOT = Path(__file__).resolve().parents[2]


def wait(check, label, timeout=45):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        value = check()
        if value:
            return value
        time.sleep(.25)
    raise AssertionError(label)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--provider', default='codex')
    parser.add_argument('--model', required=True)
    args = parser.parse_args()
    game = GameClient(GAME)
    original = game.require_fixture()
    request = game.request
    base = GAME / 'saves/too-many-agents-development'
    other = GAME / 'saves/too-many-agents-development-other'
    assert not other.exists(), 'Use a fresh dedicated client; the other guarded world already exists'
    evidence = GAME / 'too-many-agents/storage-acceptance'
    evidence.mkdir(exist_ok=True)
    assert not (evidence / 'original-save').exists(), 'Retained evidence exists; do not rerun over it'

    def ui(action, **args):
        return request('/v1/ui', {'action': action, **args})

    def command(text):
        return request('/v1/command', {'session': request('/v1/state')['session'], 'command': text})

    def leave():
        ui('dev_leave')
        wait(lambda: request('/v1/state')['state'] != 'world', 'Save/disconnect')

    def open_world(path):
        ui('dev_open_world', name=path.name)
        wait(lambda: request('/v1/state')['state'] == 'world', 'Open guarded world')
        wait(lambda: request('/v1/agents/projects')['world'].get('directory') == str(path), 'Publish world')

    def choose(label):
        button = next(w for w in ui('widgets')['widgets'] if w['label'] == label)
        ui('click', x=button['x'] + button['width'] / 2, y=button['y'] + button['height'] / 2)

    def resolve(choice):
        request('/v1/agents/projects', {'operation': 'world-resolve', 'choice': choice})
        return wait(lambda: (w if not (w := request('/v1/agents/projects')['world']).get('needsDecision') else None), 'Resolve world')

    def agent_ready(agent_id):
        return wait(lambda: (a if (a := request('/v1/agents/' + agent_id)).get('bodyLoaded') and a.get('threadId') and a.get('status') == 'idle' else None), 'Real agent turn', 120)

    if request('/v1/state')['screen'] != 'game':
        ui('close')
    command('gamemode creative @s')
    command('tp @s 168 -60 164')
    command('fill 164 -60 168 172 -53 168 stone')
    time.sleep(1)
    ui('dev_focus')
    native.command('item replace entity @s weapon.mainhand with too_many_agents:screen')
    native.place((169.5, -57.5), (166.5, -55.5))
    screen = native.wait_for(lambda s: bool(s['screens']))['screens'][0]['id']
    agent = request('/v1/agents/spawn', {'name': 'Storage identity', 'projectId': 'minecraft',
        'providerId': args.provider, 'model': args.model, 'reasoningLevel': 'low', 'mode': 'creative',
        'initialTask': 'Reply STORAGE_READY. Do not use tools.'})
    agent = agent_ready(agent['id'])
    agent_id, body_id, thread_id = agent['id'], agent['body']['entityUuid'], agent['threadId']
    run_script(game, agent_id, "await bot.creative.setInventorySlot(36, new Item(bot.registry.itemsByName.diamond.id, 7)); return true;")
    inventory = request('/v1/agents/' + agent_id + '/inventory', {})
    assert any(s.get('count') == 7 and s.get('id') == 'minecraft:diamond' for s in inventory['slots']), inventory
    local = GAME / 'too-many-agents/local'
    world_id = original['id']
    workspace = local / 'workspaces' / world_id
    project = next(p for p in request('/v1/agents/projects')['projects'] if p['id'] == agent['projectId'])
    assert project['folder'] == str(workspace), project
    marker = workspace / 'durable-marker.txt'
    marker.write_text('Durable workspace stays with the world identity.\n')
    success(agent_id, 'screen_open', screen=screen, kind='file', target='.')
    native.wait_for(lambda s: any(r['id'] == screen and r['url'].startswith('tma://files/') for r in s['screens']))
    url = native.screen_row(screen)['url']
    environment_id = agent['thread']['environmentId']
    env = json.loads(subprocess.check_output(['bb', 'environment', 'show', environment_id, '--json']))
    assert str(workspace) in json.dumps(env), env
    (evidence / 'fixture.json').write_text(json.dumps({'worldId': world_id, 'agentId': agent_id, 'bodyId': body_id,
        'threadId': thread_id, 'environmentId': environment_id, 'workspace': str(workspace), 'screen': screen}, indent=2))
    print('PASS: real conversation uses the durable local workspace', flush=True)

    leave()
    assert set(json.loads((base / 'too-many-agents/world.json').read_text())) == {'id'}
    assert not (base / 'too-many-agents/workspace').exists()
    assert not (base / 'too-many-agents/bodies.json').exists()
    assert not (base / 'too-many-agents/bb-bodies.json').exists()
    records = local / 'worlds' / world_id / 'agents.json'
    saved_records = json.loads(records.read_text())
    assert next(a for a in saved_records['agents'] if a['id'] == agent_id)['threadId'] == thread_id
    shutil.copytree(base, evidence / 'original-save')
    base.rename(other)
    open_world(other)
    assert request('/v1/agents/projects')['world']['needsDecision']
    assert not any(s.get('url') for s in ui('screens')['index']['screens'])
    moved = resolve('move')
    assert moved['id'] == world_id
    restored = agent_ready(agent_id)
    assert restored['threadId'] == thread_id and restored['body']['entityUuid'] == body_id
    assert restored['thread']['environmentId'] == environment_id and marker.is_file()
    wait(lambda: next((s for s in ui('screens')['index']['screens'] if s['id'] == screen and s['url'] == url), None), 'Moved screen content')
    print('PASS: moving save keeps body, thread, environment, workspace and local screen content', flush=True)

    leave()
    shutil.copytree(other, base)
    open_world(base)
    assert request('/v1/agents/projects')['world']['needsDecision']
    copied = resolve('copy')
    copy_id = copied['id']
    assert copy_id != world_id
    wait(lambda: (local / 'worlds' / copy_id / 'agents.json').exists(), 'Load new local registry')
    wait(lambda: not request('/v1/agents'), 'Copied agents removed')
    wait(lambda: not any(e.get('agent') for e in request('/v1/state')['server']['entities']), 'Copied body removed')
    assert not any(e['type'] == 'minecraft:item' and e['name'] == 'Diamond'
        for e in request('/v1/state')['server']['entities']), 'Copied body dropped its inventory'
    assert not any(s['url'] or s.get('openedBy') for s in ui('screens')['index']['screens'])
    assert request('/v1/agents/projects')['world']['unownedBodies'] == 0, 'A chosen copy must not ask again'
    copy_workspace = local / 'workspaces' / copy_id
    wait(lambda: copy_workspace.exists(), 'Copy workspace')
    assert not list(copy_workspace.iterdir()), 'Copy workspace must start empty'
    assert marker.is_file() and json.loads(records.read_text()) == saved_records
    print('PASS: copy has empty workspace, blank screens and no inherited agents; original records untouched', flush=True)

    leave()
    base.rename(evidence / 'copy-save')
    other.rename(base)
    open_world(base)
    resolve('move')
    agent_ready(agent_id)
    restored_inventory = request('/v1/agents/' + agent_id + '/inventory', {})
    assert restored_inventory['slots'] == inventory['slots'], 'Copy changed the original inventory'
    print('PASS: original still reconnects after opening its separate copy', flush=True)

    leave()
    records.write_text('{broken json')
    open_world(base)
    unowned = lambda count: request('/v1/agents/projects')['world'].get('unownedBodies') == count
    wait(lambda: unowned(1), 'Body without readable records waits for confirmation')
    aside = next(records.parent.glob('agents.json.unreadable-*'))
    assert aside.read_text() == '{broken json', 'Unreadable bytes must be set aside unchanged'
    assert not request('/v1/agents'), 'Unparsed registry must not publish partial agents'
    wait(lambda: ui('widgets')['screen'] == 'Prompt', 'Confirmation prompt')
    choose('Not now')
    time.sleep(3)
    assert any(e.get('uuid') == body_id for e in request('/v1/state')['server']['entities']), 'Declining removed the body'
    leave()
    records.write_text(json.dumps(saved_records, indent=2))
    aside.unlink()
    open_world(base)
    agent_ready(agent_id)
    assert unowned(0)
    print('PASS: unreadable records are set aside; the body stays frozen until confirmed; restoring records reconnects', flush=True)

    # Last, since it ends the fixture agent: confirming removes bodies without records, without dropping items.
    leave()
    (evidence / 'agents.json').write_text(records.read_text())
    records.unlink()
    open_world(base)
    wait(lambda: unowned(1), 'Body without records waits for confirmation')
    wait(lambda: ui('widgets')['screen'] == 'Prompt', 'Confirmation prompt')
    choose('Remove')
    wait(lambda: not any(e.get('uuid') == body_id for e in request('/v1/state')['server']['entities']), 'Confirmed body removed')
    assert unowned(0)
    assert not any(e['type'] == 'minecraft:item' and e['name'] == 'Diamond'
        for e in request('/v1/state')['server']['entities']), 'Removed body dropped its inventory'
    print('PASS: one confirmation removes bodies without local records', flush=True)
    (evidence / 'result.json').write_text(json.dumps({'passed': True, 'originalWorld': world_id, 'copyWorld': copy_id,
        'thread': thread_id, 'environment': environment_id, 'workspace': str(workspace)}, indent=2))


if __name__ == '__main__':
    main()
