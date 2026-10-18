#!/usr/bin/env python3
"""Native station forms and survival one-for-one inventory conversion in the guarded world."""
import json
import time
import uuid

from stations_acceptance import Game, GAME, ROOT, passed, row, local_binding, block_project
from composer_ui import ComposerUI


def wait(check, timeout=10):
    deadline = time.monotonic() + timeout
    while True:
        value = check()
        if value:
            return value
        assert time.monotonic() < deadline, 'Timed out waiting for native UI'
        time.sleep(.1)


class UI:
    def __init__(self, game):
        self.game = game

    def widgets(self):
        state = self.game.ui('widgets')
        if state.get('inventoryAgents'):
            state['widgets'] = state['inventoryAgents']['widgets']
            state['pointing'] = state['inventoryAgents'].get('pointing')
        return state

    def button(self, label):
        # Scroll the real form; click only a reported visible native widget.
        wait(lambda: self.widgets()['screen'] != 'game')
        self.game.ui('scroll', x=100, y=100, delta=100)
        for _ in range(35):
            state = self.widgets()
            match = next((w for w in state.get('widgets', []) if w.get('label') == label and w.get('visible', True)), None)
            # A partially visible form row is reported but clipped above the fixed Done footer.
            bottom = state['height'] - 48 if state['screen'] in ('StationScreen', 'ProjectBlockScreen', 'ProjectScreen') and label != 'Done' else state['height']
            if match and 0 <= match['y'] and match['y'] + match['height'] <= bottom:
                assert match.get('active', True), match
                return self.game.ui('click', x=match['x'] + match['width']/2, y=match['y'] + match['height']/2)
            self.game.ui('scroll', x=state['width']/2, y=state['height']/2, delta=-3)
        raise AssertionError(('Widget not found', label, self.widgets()))

    def input(self, label, value):
        self.button(label)
        self.game.ui('text', text=value)

    def stepper_plus(self, value):
        state = self.widgets()
        widget = next(w for w in state['widgets'] if w['label'] == str(value) and w.get('visible', True))
        self.game.ui('click', x=widget['x'] + 28, y=widget['y'] + widget['height'] / 2)

    def stepper_minus(self, value):
        state = self.widgets()
        widget = next(w for w in state['widgets'] if w['label'] == str(value) and w.get('visible', True))
        self.game.ui('click', x=widget['x'] - 10, y=widget['y'] + widget['height'] / 2)

    def stepper_plus_active(self, value):
        state = self.widgets()
        amount = next(w for w in state['widgets'] if w['label'] == str(value) and w.get('visible', True))
        plus = next(w for w in state['widgets'] if w['label'] == '+' and w['x'] == amount['x'] + 28)
        return plus['active']

    def block_choice(self, index):
        state = self.widgets()
        button = next(w for w in state['widgets'] if w['label'] == 'Project')
        self.game.ui('click', x=button['x'] + button['width'] / 2, y=button['y'] + button['height'] / 2)
        projects = [p for p in self.game.request('/v1/agents/projects')['projects'] if p.get('kind') != 'world']
        visible = max(3, min(len(projects) + 2, (state['height'] - button['y'] - 24) // 12))
        offset = max(0, index - visible + 1)
        for _ in range(offset):
            self.game.ui('scroll', x=button['x'] + 30, y=button['y'] + 27, delta=-1)
        self.game.ui('click', x=button['x'] + 30, y=button['y'] + 27 + (index - offset) * 12)

    def block_project(self, project_name):
        projects = [p for p in self.game.request('/v1/agents/projects')['projects'] if p.get('kind') != 'world']
        self.block_choice(1 + next(i for i, p in enumerate(projects) if p['name'] == project_name))

    def new_block_project(self):
        projects = [p for p in self.game.request('/v1/agents/projects')['projects'] if p.get('kind') != 'world']
        self.block_choice(len(projects) + 1)

    def slots(self):
        return self.widgets()['stationItems']['slots']

    def slot(self, index):
        return next(s for s in self.slots() if s['slot'] == index)

    def click_slot(self, index):
        slot = self.slot(index)
        self.game.ui('click', x=slot['x']+8, y=slot['y']+8)

    def items(self):
        wait(lambda: self.widgets().get('stationItems'))


def assignment(game, fixture):
    marker, settings = fixture['marker'], fixture['settings']
    ui = UI(game)
    projects = game.request('/v1/agents/projects')['projects']
    original = next(p for p in projects if p['id'] == settings['projectId'])
    other = next(p for p in projects if p.get('kind') == 'standard' and p['id'] != original['id'])
    game.ui('project_block', pos=marker)
    assert ui.widgets()['stationItems']['projectId'] == original['id']
    ui.block_project(other['name'])
    ui.items()
    # Rebind a configured station and retain every other setting and item component.
    ui.click_slot(30)
    ui.click_slot(0)
    wait(lambda: ui.slot(1)['count'] == 1)
    preview = ui.slot(1)['station']
    for key, value in settings.items():
        assert preview[key] == (other['id'] if key == 'projectId' else value), (key, preview)
    ui.click_slot(1)
    ui.click_slot(30)
    # Blank stations can be processed too; native shift-click must consume one per output.
    ui.click_slot(29)
    ui.click_slot(0)
    wait(lambda: ui.slot(0)['count'] == 2)
    game.ui('dev_inventory_click', slot=1, button=0, click='QUICK_MOVE')
    wait(lambda: ui.slot(0)['count'] == 0 and ui.slot(1)['count'] == 0)
    game.ui('close')
    inventory = game.station('read', pos=marker)['inventory']
    stations = [s for s in inventory if s['item'] == 'too_many_agents:station']
    assert sum(s['count'] for s in stations) == 3, stations
    assert all(local_binding(game, s['components']['too_many_agents:station']['projectRef'])['projectId'] == other['id'] for s in stations), stations
    assert all(other['id'] not in json.dumps(s['components']) for s in stations), stations
    assert all('Input marker' in json.dumps(s['components']) for s in stations), stations
    assert sum(s['count'] for s in stations if settings['name'] in json.dumps(s['components'])) == 1
    assert block_project(game, marker) == other['id']
    assert other['id'] not in json.dumps(game.station('read', pos=marker)['blockEntity'])
    passed('project form changes its binding; native slot rebinds configured and blank stations with exact shift-click item conservation')


def spawning(game, fixture):
    ui = UI(game)
    game.ui('station', pos=fixture['pos'])
    ui.button('Spawn agent here')
    composer = ComposerUI(game.ui)
    composer.wait(lambda: (c if (c := composer.control('M')) and c['label'] == 'GPT-6-Luna' and not c['locked'] else None))
    project_name = next(p['name'] for p in game.request('/v1/agents/projects')['projects']
                        if p['id'] == fixture['settings']['projectId'])
    assert composer.control('P')['label'] == project_name and composer.control('P')['locked']
    assert composer.control('B')['label'] == 'Fox'
    composer.send('Reply exactly station-ui-started. Do not use tools.')
    agent_id = wait(lambda: row(game.station('read', pos=fixture['pos']), fixture['pos'])['agentId'])
    fixture['agentId'] = agent_id
    (GAME/'too-many-agents/station-ui-fixture.json').write_text(json.dumps(fixture))
    path = '/v1/agents/' + agent_id
    def replied():
        agent = game.request(path)
        if not agent.get('threadId') or agent['status'] != 'idle':
            return False
        transcript = game.request(path+'/transcript', {'includeNestedRows':'true','summaryOnly':'false'})
        return any('station-ui-started' in r.get('text', '') for r in transcript['rows'] if r.get('role') == 'assistant')
    wait(replied, 120)
    agent = game.request(path)
    assert agent['projectId'] == fixture['settings']['projectId']
    assert agent['settings']['body'] == 'minecraft:fox' and agent['executionOptions']['model'] == 'gpt-6-luna'
    assert agent['executionOptions']['reasoningLevel'] == 'low'
    transcript = game.request(path+'/transcript', {'includeNestedRows':'true','summaryOnly':'false'})
    assert any('station-ui-started' in r.get('text', '') for r in transcript['rows'] if r.get('role') == 'assistant')
    passed('Spawn agent here opens the ordinary draft with fixed project and station defaults, then starts a real BB turn')
    game.ui('station', pos=fixture['pos'])
    wait(lambda: ui.widgets()['screen'] == 'BlockScreen')
    assert next(w for w in ui.widgets()['widgets'] if w['label'] == 'Project')['active'] is False
    assert not any(w['label'] == 'Spawn agent here' for w in ui.widgets()['widgets'])
    occupant = game.request(path)['name']
    assert any(w['label'] == occupant for w in ui.widgets()['widgets'])
    passed('occupied station disables project changes and replaces spawning with its occupant')


def editing(game, fixture):
    game.ui('station', pos=fixture['pos'])
    ui = UI(game)
    ui.button('Settings…')
    wait(lambda: ui.widgets()['screen'] == 'StationScreen')
    original_scale = ui.widgets()['guiScale']
    for scale in (2, 3):
        game.ui('dev_gui_scale', scale=scale)
        wait(lambda: ui.widgets()['guiScale'] == scale)
        game.ui('screenshot')
        (GAME/f'too-many-agents/station-settings-scale-{scale}.png').write_bytes(
            (GAME/'too-many-agents/screen.png').read_bytes())
    game.ui('dev_gui_scale', scale=original_scale)
    wait(lambda: ui.widgets()['guiScale'] == original_scale)
    ui.input('Name', fixture['settings']['name']+' edited')
    ui.stepper_plus(5)
    ui.stepper_plus(4)
    ui.input('Instructions', 'Next spawn only.\nSecond line.')
    ui.button('fox ▾')
    ui.button('pig')
    ui.button('GPT-6-Luna ▾')
    ui.button('GPT-6-Astra')
    game.ui('close')
    updated = wait(lambda: (s if (s := row(game.station('read', pos=fixture['pos']), fixture['pos']))['radius'] == 3 else None))
    assert updated['height'] == 5 and updated['instructions'] == 'Next spawn only.\nSecond line.'
    assert updated['body'] == 'minecraft:pig' and updated['model'] == 'gpt-6-astra'
    agent = game.request('/v1/agents/'+fixture['agentId'])
    assert agent['settings']['body'] == 'minecraft:fox' and agent['executionOptions']['model'] == 'gpt-6-luna'
    fixture['station'] = updated
    (GAME/'too-many-agents/station-ui-fixture.json').write_text(json.dumps(fixture))
    passed('native editors save multiline instructions and area changes; occupied execution/body edits affect only future spawns')


def place_screen(game, pos):
    x, y, z = pos
    for screen in game.ui('screens')['screens']:
        if screen['pos'] == f'{x}, {y}, {z}':
            game.command(f"kill {screen['id']}")
    wait(lambda: not any(s['pos'] == f'{x}, {y}, {z}' for s in game.ui('screens')['screens']))
    game.command(f'fill {x-3} {y-3} {z-2} {x+3} {y+3} {z+1} air')
    game.command(f'fill {x-3} {y-3} {z+1} {x+3} {y+3} {z+1} stone')
    # Stand squarely within placement reach, after the teleport reaches the native client.
    game.command(f'fill {x-1} {y-3} {z-2} {x+1} {y-3} {z} stone')
    game.command(f'tp @s {x+.5} {y-2} {z-1.5}')
    wait(lambda: abs(game.ui('screens')['player']['x'] - (x+.5)) < .1 and
         abs(game.ui('screens')['player']['z'] - (z-1.5)) < .1)
    wait(lambda: game.station('read', pos=[x, y, z+1])['block'] == 'minecraft:stone')
    game.command('item replace entity @s weapon.mainhand with too_many_agents:screen')
    game.ui('dev_focus', active=True)
    wait(lambda: game.ui('screens')['windowActive'])
    game.ui('dev_aim', x=x + .5, y=y + .5, z=z + 1)
    wait(lambda: game.request('/v1/state').get('crosshair', {}).get('position') == [x, y, z + 1])
    game.ui('dev_press', button=1)
    time.sleep(.2)
    wait(lambda: game.ui('screens')['placement']['active'])
    game.ui('dev_aim', x=x + .5, y=y + .5, z=z + 1)
    wait(lambda: game.request('/v1/state').get('crosshair', {}).get('position') == [x, y, z + 1])
    game.ui('dev_press', button=1)
    time.sleep(.2)
    wait(lambda: not game.ui('screens')['placement']['active'])
    return wait(lambda: next((s for s in game.ui('screens')['screens'] if s['pos'] == f'{x}, {y}, {z}'), None))


def survey_pointing(game, fixture):
    ui = UI(game)
    if game.request('/v1/state')['screen'] != 'game':
        game.ui('close')
    game.command('gamemode creative @s')
    game.command('tp @s 168 -60 165')
    game.command('setblock 171 -61 167 stone')
    pos = [171, -60, 167]
    screen_pos = [171, -58, 168]
    native_screen = place_screen(game, screen_pos)
    game.station('give', kind='station', slot=0, settings={'name':'Survey '+uuid.uuid4().hex[:6],
        'radius':1, 'height':5, 'projectId':fixture['settings']['projectId']})
    linked = row(game.station('place', pos=pos, slot=0), pos)
    time.sleep(.5)
    game.ui('station', pos=pos)
    ui.button('Show area')
    wait(lambda: ui.widgets()['survey']['on'])
    links = [link for link in ui.widgets()['survey']['screenLinks'] if link['stationId'] == linked['id']]
    shared = game.request('/v1/agents/projects')['world']['screenLinks']
    assert ui.widgets()['survey']['screenLinks'] == shared
    assert any(link['screenId'] == native_screen['id'] and link['stationId'] == linked['id'] for link in links), links
    game.ui('dev_look', x=screen_pos[0], y=screen_pos[1], z=screen_pos[2])
    game.ui('dev_aim', x=screen_pos[0] + .5, y=screen_pos[1] + .5, z=screen_pos[2] + .5)
    time.sleep(.3)
    game.ui('screenshot')
    (GAME/'too-many-agents/station-survey.png').write_bytes((GAME/'too-many-agents/screen.png').read_bytes())
    passed('native screen fixture links to the station and appears in the shared Show area survey')
    screen_id = native_screen['id']
    game.ui('chat', agentId=fixture['agentId'])
    assert ui.widgets()['pointing'] is None, ui.widgets()
    game.ui('close')
    world_id = game.request('/v1/agents/projects')['world']['worldProjectId']
    world_agent = game.request('/v1/agents/spawn', {'projectId': world_id,
        'name': 'Station UI world pointing '+uuid.uuid4().hex[:6], 'providerId':'codex',
        'model':'gpt-6-luna', 'reasoningLevel':'low'})['id']
    game.ui('dev_aim', x=screen_pos[0] + .5, y=screen_pos[1] + .5, z=screen_pos[2] + .5)
    game.ui('chat', agentId=world_agent)
    pointing = ui.widgets()['pointing']
    assert pointing['target']['type'] == 'screen' and pointing['target']['id'] == screen_id, pointing
    game.ui('screenshot')
    (GAME/'too-many-agents/station-pointing-world-agent.png').write_bytes(
        (GAME/'too-many-agents/screen.png').read_bytes())
    ComposerUI(game.ui).send('Reply only with the exact UUID of the screen I am pointing at from the user context. Do not use tools.')
    path = '/v1/agents/'+world_agent
    def answered():
        agent = game.request(path)
        if not agent.get('threadId') or agent['status'] != 'idle':
            return False
        return any(screen_id in r.get('text','') for r in game.request(path+'/transcript',
            {'threadId':agent['threadId'],'includeNestedRows':'true','summaryOnly':'false'})['rows'] if r.get('role')=='assistant')
    wait(answered,120)
    passed('pointing reaches a world-agent message with screen type/id/name; project-agent context stays empty')
    game.ui('close')
    game.ui('survey', on=False)
    game.station('break', pos=pos)
    game.command(f'kill {native_screen["id"]}')
    wait(lambda: not any(s['id'] == native_screen['id'] for s in game.ui('screens')['screens']))
    game.command(f'setblock {screen_pos[0]} {screen_pos[1]} {screen_pos[2]} air')
    game.request('/v1/agents/'+world_agent+'/archive', {})
    game.request('/v1/agents/'+world_agent+'/remove', {})


def project_form_and_edit(game, fixture):
    game.command('tp @s 351 -60 349')
    time.sleep(.5)
    game.ui('project_block', pos=fixture['marker'])
    ui = UI(game)
    ui.new_block_project()
    wait(lambda: ui.widgets()['screen'] == 'ProjectScreen')
    original_scale = ui.widgets()['guiScale']
    labels = {w['label'] for w in ui.widgets()['widgets']}
    assert 'Name' in labels and 'Choose…' in labels and 'Create project' in labels, labels
    game.ui('dev_gui_scale', scale=3)
    wait(lambda: ui.widgets()['guiScale'] == 3)
    game.ui('screenshot')
    (GAME/'too-many-agents/project-create-scale-3.png').write_bytes(
        (GAME/'too-many-agents/screen.png').read_bytes())
    game.ui('dev_gui_scale', scale=original_scale)
    wait(lambda: ui.widgets()['guiScale'] == original_scale)
    colors = {'White', 'Orange', 'Magenta', 'Light Blue', 'Yellow', 'Lime', 'Pink', 'Gray',
              'Light Gray', 'Cyan', 'Purple', 'Blue', 'Brown', 'Green', 'Red', 'Black'}
    assert colors.intersection(labels), labels
    game.ui('close')
    wait(lambda: ui.widgets()['screen'] == 'BlockScreen')

    folder = GAME/'stations-ui-project'
    folder.mkdir(exist_ok=True)
    assert not any(p.get('folder') == str(folder) for p in game.request('/v1/agents/projects')['projects'])
    project = game.request('/v1/agents/projects', {'operation':'create',
        'name':'Station UI project '+uuid.uuid4().hex[:6], 'folder':str(folder), 'color':'light_blue'})
    project_id = project['id']
    wait(lambda: any(p['id'] == project_id for p in game.request('/v1/agents/projects')['projects']))
    game.station('configure_project', pos=fixture['marker'], projectId=project_id)
    game.ui('close')
    wait(lambda: ui.widgets()['screen'] == 'game')
    game.ui('project_block', pos=fixture['marker'])
    wait(lambda: ui.widgets()['screen'] == 'BlockScreen')
    ui.block_project(project['name'])
    wait(lambda: block_project(game, fixture['marker']) == project_id)
    game.ui('close')
    wait(lambda: ui.widgets()['screen'] == 'game')
    game.ui('project_block', pos=fixture['marker'])
    wait(lambda: ui.widgets()['screen'] == 'BlockScreen')
    assert block_project(game, fixture['marker']) == project_id
    ui.button('Settings…')
    wait(lambda: ui.widgets()['screen'] == 'ProjectScreen')
    assert any(w['label'] == 'Choose…' for w in ui.widgets()['widgets'])
    fields = ui.widgets()['widgets']
    assert next(w for w in fields if w['label'] == 'Name')['text'] == project['name']
    assert any(folder.name in w['label'] for w in fields)
    for scale in (2, 3):
        game.ui('dev_gui_scale', scale=scale)
        wait(lambda: ui.widgets()['guiScale'] == scale)
        game.ui('screenshot')
        (GAME/f'too-many-agents/project-settings-scale-{scale}.png').write_bytes(
            (GAME/'too-many-agents/screen.png').read_bytes())
    game.ui('dev_gui_scale', scale=original_scale)
    wait(lambda: ui.widgets()['guiScale'] == original_scale)
    edited_name = 'Renamed station UI '+uuid.uuid4().hex[:6]
    ui.input('Name', edited_name)
    ui.button('Pink')
    game.ui('close')
    wait(lambda: ui.widgets()['screen'] == 'BlockScreen')
    updated = wait(lambda: next((p for p in game.request('/v1/agents/projects')['projects']
        if p['id'] == project_id and p['name'] == edited_name and p['color'] == 'pink'), None))
    assert updated['id'] == project_id
    assert block_project(game, fixture['marker']) == project_id
    assert project_id not in json.dumps(game.station('read', pos=fixture['marker'])['blockEntity'])
    game.station('configure_project', pos=fixture['marker'], projectId=fixture['settings']['projectId'])
    game.request('/v1/agents/projects', {'operation':'remove', 'projectId':project_id})
    game.ui('close')
    wait(lambda: ui.widgets()['screen'] == 'game')
    passed('creation form exposes native controls; the explicitly selected project form edits and saves its name and dye color')


def discard_removed_station_draft(game):
    ui = UI(game)
    pos = [352, -60, 351]
    settings = {'name':'Discard '+uuid.uuid4().hex[:6], 'radius':49, 'height':5}
    game.command('gamemode creative @s')
    game.command('tp @s 351 -60 349')
    if game.station('read', pos=pos)['block'] == 'too_many_agents:station':
        game.station('break', pos=pos)
    game.station('give', kind='station', slot=0, settings=settings)
    placed = game.station('place', pos=pos, slot=0)
    assert placed['block'] == 'too_many_agents:station', placed
    def open_station():
        try:
            game.ui('station', pos=pos)
            return ui.widgets()['screen'] == 'BlockScreen'
        except AssertionError as error:
            if 'not loaded at that position' in str(error):
                return False
            raise
    wait(open_station)
    ui.button('Settings…')
    wait(lambda: any(w['label'] == '99' for w in ui.widgets()['widgets']) and
         next(w for w in ui.widgets()['widgets'] if w['label'] == 'Name').get('text') == settings['name'])
    assert not ui.stepper_plus_active(99)
    ui.stepper_plus(99)
    assert any(w['label'] == '99' for w in ui.widgets()['widgets'])
    ui.stepper_minus(99)
    game.command(f'setblock {pos[0]} {pos[1]} {pos[2]} air')
    game.ui('key', key=256)
    wait(lambda: ui.widgets()['screen'] == 'StationScreen' and ui.stepper_plus_active(97))
    game.ui('key', key=256)
    wait(lambda: ui.widgets()['screen'] == 'game')
    assert game.station('read', pos=pos)['block'] == 'minecraft:air'
    passed('width stepper blocks values above 99; after block removal, a failed save is discarded with Escape again')


def main():
    game = Game()
    if game.request('/v1/state')['screen'] != 'game':
        game.ui('close')
    game.command('gamemode creative @s')
    game.command('tp @s 351 -60 347')
    game.command('fill 346 -60 344 358 -53 354 air')
    game.command('fill 346 -61 344 358 -61 354 stone')
    project = next(p for p in game.request('/v1/agents/projects')['projects']
                   if p.get('kind') == 'standard' and p.get('folder') == str(ROOT))
    name = 'UI desk ' + uuid.uuid4().hex[:6]
    settings = {'name': name, 'projectId': project['id'], 'radius': 2, 'height': 4,
        'body': 'minecraft:fox', 'instructions': 'Copied from the native station screen.',
        'behaviors': {'idle': {'type': 'spin'}}, 'model': 'gpt-6-luna', 'reasoningLevel': 'low', 'providerId': 'codex'}
    pos, marker = [352, -60, 350], [354, -60, 350]
    game.station('give', kind='station', slot=0, settings=settings)
    source = row(game.station('place', pos=pos, slot=0), pos)
    game.station('give', kind='project', slot=0)
    game.station('place', pos=marker, slot=0)
    game.station('configure_project', pos=marker, projectId=project['id'])
    game.command('clear @s too_many_agents:station')
    game.command('item replace entity @s hotbar.0 with too_many_agents:station[minecraft:custom_name=\'{"text":"Input marker"}\'] 3')
    game.command('item replace entity @s hotbar.1 with air')
    game.command('gamemode survival @s')
    # Let the native placement/teleport packets reach the client before its right-click.
    time.sleep(.5)
    game.ui('dev_aim', x=pos[0] + .5, y=pos[1] + .5, z=pos[2] + .5)
    wait(lambda: game.request('/v1/state')['crosshair'].get('block') == 'too_many_agents:station')
    game.ui('dev_mouse', button=1)
    wait(lambda: game.ui('widgets')['screen'] == 'BlockScreen')
    assert game.ui('widgets')['stationItems']['projectId'] == project['id']
    ui = UI(game)
    ui.button('Show area')
    wait(lambda: game.ui('widgets')['survey']['on'] and game.ui('widgets')['survey']['visibleBoxes'] >= 1)
    game.ui('survey', on=False)
    game.ui('station', pos=pos)
    passed('native right-click opens station controls; Show area activates its outline')
    ui.items()
    wait(lambda: ui.slot(29)['count'] == 3)
    ui.click_slot(29)
    ui.click_slot(0)
    wait(lambda: ui.slot(0)['count'] == 3 and ui.slot(1)['count'] == 1)
    preview = ui.slot(1)['station']
    for key, value in settings.items():
        assert preview[key] == value, (key, preview)
    assert not preview['id'] and not preview['agentId'], preview
    ui.click_slot(1)
    wait(lambda: ui.slot(0)['count'] == 2)
    ui.click_slot(30)
    wait(lambda: ui.slot(30)['count'] == 1)
    game.ui('close')
    inventory = wait(lambda: game.station('read', pos=pos)['inventory'])
    stations = [s for s in inventory if s['item'] == 'too_many_agents:station']
    assert sum(s['count'] for s in stations) == 3, stations
    copies = [s for s in stations if name in json.dumps(s['components'])]
    assert sum(s['count'] for s in copies) == 1, stations
    assert all('Input marker' in json.dumps(s['components']) for s in stations), stations
    passed('native survival copy slot consumes one input, preserves unrelated components and returns unused input on close')
    fixture = {'pos':pos,'marker':marker,'station':source,'settings':settings}
    (GAME/'too-many-agents/station-ui-fixture.json').write_text(json.dumps(fixture))
    assignment(game, fixture)
    spawning(game, fixture)
    editing(game, fixture)
    survey_pointing(game, fixture)
    project_form_and_edit(game, fixture)
    discard_removed_station_draft(game)
    game.request('/v1/agents/'+fixture['agentId']+'/archive', {})


if __name__ == '__main__':
    main()
