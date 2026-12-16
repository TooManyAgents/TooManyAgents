#!/usr/bin/env python3
"""Show a chat with everything BB can put in one, in a development client's agent view.

No agent or BB thread is involved: rows and interactions are shaped as BB sends them,
images and pages come from tools/fixtures/chat/, and diagrams render through the plugin.

  tools/fixtures/chat.py --client alpha                 Minecraft font
  tools/fixtures/chat.py --client alpha --modern-font   Inter and JetBrains Mono
  tools/fixtures/chat.py --client alpha --expanded      every row opened
"""
import argparse
from itertools import count
import json
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from game_client import GameClient, game_directory  # noqa: E402

FOLDER = Path(__file__).resolve().parent / 'chat'
THREAD = 'thr_preview'
START = 1_790_000_000_000
seq = count(1)


def row(kind, status='completed', turn='t1', seconds=0, **fields):
    n = next(seq)
    at = START + seconds * 1000
    return {'id': f'{THREAD}:{n}', 'threadId': THREAD, 'turnId': turn, 'kind': kind, 'status': status,
            'sourceSeqStart': n, 'sourceSeqEnd': n, 'createdAt': at, 'startedAt': at,
            'completedAt': None if status == 'pending' else at + 2000, **fields}


def work(kind, label, heading, glyph, status='completed', **fields):
    pending, completed = label
    return row('work', status, workKind=kind, callId=f'call-{kind}',
               presentation={'label': {'pending': pending, 'completed': completed}, 'icon': {'glyph': glyph}, 'title': heading},
               **fields)


def command(text, output='', exit_code=0, status='completed', intents=(), approval=None, **fields):
    return work('command', ('Running command', 'Ran command'), text, 'Terminal', status, command=text, cwd='',
                exitCode=exit_code, output=output, source=None, activityIntents=list(intents), approvalStatus=approval, **fields)


def file_change(path, kind, diff=None, added=0, removed=0, move=None, stderr=None, status='completed'):
    return work('file-change', ('Editing file', 'Edited file'), Path(path).name, 'EditFile', status,
                change={'path': path, 'kind': kind, 'diff': diff, 'diffStats': {'added': added, 'removed': removed}, 'movePath': move},
                stdout=None, stderr=stderr, approvalStatus=None)


def system(title, operation=None, status='completed', detail=None, kind='operation', **fields):
    return row('system', status, systemKind=kind, operationKind=operation, title=title, detail=detail, **fields)


def message(role, text, turn='t1', **fields):
    return row('conversation', None, turn, role=role, text=text, messageSeq=next(seq), **fields)


def mentioned(*parts):
    """Text with BB mention ranges: plain strings, or (text, resource) pairs."""
    text, mentions = '', []
    for part in parts:
        if isinstance(part, tuple):
            mentions.append({'start': len(text), 'end': len(text) + len(part[0]), 'resource': part[1]})
            part = part[0]
        text += part
    return text, mentions


def attachments(images=(), files=()):
    return {'webImages': 0, 'localImages': len(images), 'localFiles': len(files), 'imageUrls': [],
            'localImagePaths': list(images), 'localFilePaths': list(files), 'localFileDetails': []}


DIFF = '''diff --git a/src/main/java/Garden.java b/src/main/java/Garden.java
index 3b18e51..a9c2f04 100644
--- a/src/main/java/Garden.java
+++ b/src/main/java/Garden.java
@@ -12,7 +12,9 @@ final class Garden {
     void plant(BlockPos at) {
-        level.setBlock(at, Blocks.OAK_SAPLING.defaultBlockState(), 3);
+        if (!level.getBlockState(at.below()).is(BlockTags.DIRT)) return;
+        level.setBlock(at, Blocks.BIRCH_SAPLING.defaultBlockState(), 3);
+        planted++;
     }
'''
BUILD = '\n'.join(f'> Task :compileJava{" UP-TO-DATE" if i % 3 else ""} ({i})' for i in range(1, 60)) + '\n\nBUILD SUCCESSFUL in 14s'


def finished_turn():
    """Settled work of every kind, folded into "Worked for" until opened."""
    children = [
        system('Reasoning', 'reasoning', detail='The saplings need dirt below them. Read Garden.java first, then check the tests.', reasoningId='r1'),
        command('sed -n 1,80p src/main/java/Garden.java && ls src/test && rg "plant\\(" src', output='final class Garden {\n  ...\n}',
                intents=[{'type': 'read', 'command': 'sed', 'name': 'sed', 'path': 'src/main/java/Garden.java'},
                         {'type': 'list_files', 'command': 'ls', 'path': 'src/test'},
                         {'type': 'search', 'command': 'rg', 'query': 'plant(', 'path': 'src'}]),
        work('file-read', ('Reading file', 'Read file'), 'Garden.java', 'FileText', path='src/main/java/Garden.java', cmd=None),
        work('search', ('Searching', 'Searched'), 'BlockTags.DIRT', 'Search', mode='content', query='BlockTags.DIRT', path='src', cmd=None),
        work('web-search', ('Searching the web', 'Searched the web'), 'minecraft sapling dirt tag 1.21',
             'Globe', queries=['minecraft sapling dirt tag 1.21', 'BlockTags.DIRT neoforge']),
        work('web-fetch', ('Fetching', 'Fetched'), 'minecraft.wiki/w/Sapling', 'Globe', url='https://minecraft.wiki/w/Sapling', pattern=None, prompt=None),
        work('plan-steps', ('Updating plan', 'Updated plan'), 'Plan', 'ListChecks', explanation='Plant only on dirt, then test in the world.',
             steps=[{'step': 'Read the planting code', 'status': 'completed'}, {'step': 'Check the block below', 'status': 'completed'},
                    {'step': 'Plant a test row', 'status': 'active'}, {'step': 'Report back', 'status': 'pending'},
                    {'step': 'Grow with bone meal', 'status': 'failed'}]),
        file_change('src/main/java/Garden.java', 'update', DIFF, 3, 1),
        file_change('src/main/java/Orchard.java', 'add', '+final class Orchard {}\n', 1, 0),
        file_change('src/main/java/OldGarden.java', 'delete', None, 0, 40),
        file_change('notes/plan.md', 'update', None, 2, 2, move='docs/plan.md'),
        file_change('src/main/resources/locked.json', 'update', None, stderr='Permission denied', status='error'),
        command('./gradlew build', output=BUILD),
        command('./gradlew test', output='GardenTest > plantsOnGrass() FAILED\n    expected: <1> but was: <0>', exit_code=1, status='error'),
        command('sleep 600', status='interrupted', exit_code=None),
        command('curl -sI https://example.com', exit_code=None, status='error', approval='denied'),
        # Claude Code on Windows: a shell command is its PowerShell tool, with Windows line endings.
        work('tool', ('Running PowerShell', 'Ran PowerShell'), None, 'Toolbox', toolName='PowerShell',
             toolArgs={'command': 'Get-ChildItem saplings | Select-Object Name, Length'},
             output='Name       Length\r\n----       ------\r\nbirch.json    412\r\noak.json      398'),
        work('tool', ('Using tool', 'Used tool'), 'Place block', 'Wrench', toolName='minecraft_place_block',
             toolArgs={'block': 'minecraft:birch_sapling', 'x': 12, 'y': 65, 'z': -30}, output='Placed birch_sapling at 12 65 -30',
             approvalStatus=None),
        work('tool', ('Using tool', 'Used tool'), 'Walk to', 'Wrench', status='error', toolName='minecraft_walk_to',
             toolArgs={'x': 400, 'y': 70, 'z': 400}, output='No path: destination is outside the box.', approvalStatus=None),
        work('image-view', ('Viewing image', 'Viewed image'), 'photo.jpg', 'Image', path='/Users/agent/project/photo.jpg'),
        work('image-generation', ('Generating image', 'Generated image'), 'tree.png', 'Image', path='/tmp/tree.png',
             prompt='A pixel-art birch sapling', error=None, transparentBackground=True),
        work('image-generation', ('Generating image', 'Generated image'), 'forest.png', 'Image', status='error', path=None,
             prompt='A whole forest', error='Image generation is unavailable for this model.', transparentBackground=False),
        work('extension', ('Showing screen', 'Showed screen'), 'Garden dashboard', 'Monitor', extensionKind='tma/screen',
             payload={'screen': 'garden'}),
        work('delegation', ('Running subagent', 'Ran subagent'), 'Survey the orchard', 'Users', toolName='spawn_agent',
             childRef='thr_child', background=False, subagentType='explorer', description='Survey the orchard',
             output='Found 14 trees; 3 need replanting.',
             childRows=[command('ls orchard', output='north.json\nsouth.json'), message('assistant', 'Found 14 trees; 3 need replanting.')]),
        work('workflow', ('Running workflow', 'Ran workflow'), 'Replant review', 'Workflow', description='Replant review',
             error=None, itemId='wf1', model='gpt-6.1-sol', summary='All three replanted trees took root.', taskStatus='completed',
             taskType='workflow', usage={'durationMs': 42000, 'toolUses': 9, 'totalTokens': 18000}, workflowName='replant',
             workflow={'phases': [{'index': 0, 'title': 'Review'}], 'agents': [
                 {'index': 0, 'attempt': 1, 'cached': False, 'lastProgressAt': START, 'model': 'gpt-6.1-sol', 'state': 'done',
                  'phaseIndex': 0, 'resultPreview': 'Looks good.'}]}),
        work('approval', ('Waiting for approval', 'Approved'), 'Network access', 'Shield', approvalKind='permission-grant',
             interactionId='done-grant', lifecycle='granted', grantScope='session', statusReason=None,
             target={'itemId': 'x', 'toolName': 'SandboxNetworkAccess'}),
        work('question', ('Asking a question', 'Asked a question'), 'Tree', 'MessageQuestion', interactionId='done-question',
             lifecycle='answered', statusReason=None,
             questions=[{'id': 'q1', 'prompt': 'Which tree should I plant?', 'shortLabel': 'Tree', 'multiSelect': False, 'allowFreeText': True,
                         'options': [{'value': 'birch', 'label': 'Birch'}, {'value': 'oak', 'label': 'Oak'}]}],
             answers={'q1': {'selected': ['birch']}}),
        work('form', ('Asking a question', 'Asked a question'), 'Cats or dogs?', 'MessageQuestion', interactionId='done-form',
             lifecycle='submitted', pluginId='provider-codex', rendererId='async-question', title='Cats or dogs?', statusReason=None),
        system('Context compacted', 'compaction'),
        system('Provider returned a deprecation warning', 'deprecation', detail='This model retires next month.'),
        system('Reconnected to provider', kind='reconnect'),
        system('Provider rate limit reached', kind='error', status='error',
               detail='Session limit reached; resets at 11:50pm.'),
    ]
    turn = row('turn', 'completed', seconds=0, summaryCount=len(children), children=children)
    turn['completedAt'] = START + 134_000
    return turn


def live_turn():
    """The turn running now: the frontier opens while it works."""
    return [
        system('Reasoning', 'reasoning', turn='t2', detail='Plant the row, then report.', reasoningId='r2'),
        command('rg -n "sapling" src', turn='t2', intents=[{'type': 'search', 'command': 'rg', 'query': 'sapling', 'path': 'src'}]),
        file_change('src/main/java/Garden.java', 'update', DIFF, 3, 1),
        command('./gradlew runClient --offline', turn='t2', status='pending', output='> Configure project :\n> Task :compileJava'),
        # A PowerShell call waits on an approval row of its own, which reads as the command waiting.
        {**work('tool', ('Running PowerShell', 'Ran PowerShell'), None, 'Toolbox', status='pending', turn='t2', toolName='PowerShell',
                toolArgs={'command': 'Remove-Item saplings\\dead.json'}, output=''), 'callId': 'call-powershell'},
        work('approval', ('Waiting for approval', 'Approved'), None, 'Shield', status='pending', turn='t2',
             approvalKind='permission-grant', interactionId='powershell', lifecycle='pending', grantScope=None, statusReason=None,
             target={'itemId': 'call-powershell', 'toolName': 'PowerShell'}),
        work('approval', ('Waiting for approval', 'Approved'), 'Edit files', 'Shield', status='pending', turn='t2',
             approvalKind='file-edit', interactionId='edit', lifecycle='waiting', target={'itemId': 'y', 'toolName': 'apply_patch'}),
    ]


def interactions():
    """Everything that can wait on the player at once."""
    def approval(id, subject, reason='', decisions=('allow_once', 'allow_for_session', 'deny')):
        return {'id': id, 'status': 'pending', 'origin': {'pluginId': 'provider-codex', 'rendererId': 'approval'},
                'payload': {'kind': 'approval', 'reason': reason, 'availableDecisions': list(decisions), 'subject': subject}}
    return [
        approval('command', {'kind': 'command', 'command': "/bin/zsh -lc 'curl -sI https://example.com'", 'cwd': '/Users/agent/project',
                             'sessionGrant': {'network': True}}, reason='Check the site is up.'),
        approval('edit', {'kind': 'file_change', 'writeScope': 'src/main/java', 'sessionGrant': {'write': ['src/main/java']}}),
        approval('grant', {'kind': 'permission_grant', 'permissions': {'network': {'enabled': True}}}, reason='Fetch the sapling list.',
                 decisions=('allow_once', 'deny')),
        approval('powershell', {'kind': 'permission_grant', 'itemId': 'call-powershell', 'toolName': 'PowerShell',
                                'permissions': {'network': None, 'fileSystem': {'read': [], 'write': ['C:\\Users\\agent\\project\\saplings']}}},
                 reason='Remove-Item saplings\\dead.json', decisions=('allow_once', 'deny')),
        approval('plan', {'kind': 'plan', 'plan': '1. Plant birches\n2. Bone meal them\n3. Report back'}, decisions=('allow_once', 'deny')),
        approval('tool', {'kind': 'tool_use', 'tool': 'minecraft_break_block',
                          'presentation': {'title': 'Break block', 'detail': 'minecraft:oak_log at 12 64 -30'}}),
        {'id': 'question', 'status': 'pending', 'origin': {'pluginId': 'provider-claude', 'rendererId': 'question'},
         'payload': {'kind': 'user_question', 'questions': [
             {'id': 'tree', 'prompt': 'Which tree should the row be?', 'multiSelect': False, 'allowFreeText': True, 'options': [
                 {'value': 'birch', 'label': 'Birch', 'description': 'Pale bark; grows fast.'},
                 {'value': 'oak', 'label': 'Oak', 'description': 'Classic; can grow large.'}]},
             {'id': 'extras', 'prompt': 'Anything else around it?', 'multiSelect': True, 'allowFreeText': False, 'options': [
                 {'value': 'path', 'label': 'Gravel path'}, {'value': 'fence', 'label': 'Fence'}, {'value': 'lamps', 'label': 'Lanterns'}]},
             {'id': 'name', 'prompt': 'What should I call the garden?', 'multiSelect': False, 'allowFreeText': True, 'options': []}]}},
        {'id': 'codex-question', 'status': 'pending', 'origin': {'pluginId': 'provider-codex', 'rendererId': 'async-question'},
         'payload': {'kind': 'form', 'title': 'Cats or dogs?', 'data': {'questions': [{'title': 'Cats or dogs?', 'options': ['Cats', 'Dogs']}]}}},
        {'id': 'form', 'status': 'pending', 'origin': {'pluginId': 'example', 'rendererId': 'settings-form'},
         'payload': {'kind': 'form', 'title': 'Configure the deploy target'}},
    ]


REQUEST, REQUEST_MENTIONS = mentioned(
    ('/plan', {'kind': 'command', 'trigger': '/', 'name': 'plan', 'source': 'command', 'origin': 'builtin', 'label': 'plan'}),
    ' Plant a row of saplings along the river using ',
    ('src/main/java/Garden.java', {'kind': 'path', 'source': 'workspace', 'entryKind': 'file', 'path': 'src/main/java/Garden.java', 'label': 'Garden.java'}),
    ', like ', ('Survey the orchard', {'kind': 'thread', 'threadId': 'thr_other', 'label': 'Survey the orchard'}), ' did.')


def fixture():
    reply = (FOLDER / 'reply.md').read_text(encoding='utf-8')
    rows = [
        system('Provisioned thread', 'thread-provisioning', turn=None, detail='Preparing workspace\nGenerated title (1s)'),
        message('user', REQUEST, mentions=REQUEST_MENTIONS,
                attachments=attachments(['photo.jpg'], ['/Users/agent/project/notes/plan.md']), turnRequest={'kind': 'message', 'status': 'accepted'}),
        finished_turn(),
        message('assistant', reply),
        message('user', '[bb system] Child thread **Survey the orchard** completed.', turn=None),
        message('user', '[bb message from thread:thr_other] The orchard survey is done; three trees need replanting.', turn=None),
        message('user', 'This one never went through.', turn=None, turnRequest={'kind': 'message', 'status': 'rejected'},
                detail='The provider is offline.'),
        # Notes from the game show as its own dim rows, folded to their first sentence.
        message('user', '<game>Your script replant.js ended: it planted 12 of 14 saplings. The spots at 14 64 -30 and 15 64 -30 '
                'have no dirt below them.\n\nIts last logs:\nplanted birch_sapling at 13 64 -30\nno dirt at 14 64 -30</game>', turn=None),
        message('user', 'Now plant them and check they grow.', turn='t2', turnRequest={'kind': 'message', 'status': 'accepted'}),
        message('user', '<game>A husk is attacking you at 12 64 -30.</game>', turn='t2'),
        *live_turn(),
        message('user', 'Use birch, not oak.', turn=None, turnRequest={'kind': 'steer', 'status': 'pending'}),
    ]
    state = {
        'id': 'preview', 'name': 'Ada', 'status': 'active', 'bodyState': 'present', 'conversation': 'active', 'providerId': 'codex',
        'provider': {'id': 'codex', 'displayName': 'Codex'}, 'projectName': 'Garden', 'projectColor': 0x6FAF7A,
        'currentWorld': True, 'minecraftAccess': True, 'canSteer': True, 'taskTitle': 'Plant a birch row',
        'executionOptions': {'model': 'gpt-6.1-sol', 'reasoningLevel': 'high', 'serviceTier': '', 'permissionMode': 'auto'},
        'interactions': interactions(),
        'queuedMessages': [
            {'id': 'q1', 'updatedAt': START, 'content': [{'type': 'text', 'text': 'Then light the path with lanterns.'}]},
            {'id': 'q2', 'updatedAt': START, 'content': [{'type': 'text', 'text': 'And take a screenshot.'}, {'type': 'image', 'path': 'photo.jpg'}]},
            {'id': 'q3', 'updatedAt': START, 'failureReason': 'Thread busy', 'content': [{'type': 'text', 'text': 'Water them too.'}]},
            # Not the player's to edit, so not listed.
            {'id': 'q4', 'updatedAt': START, 'content': [{'type': 'text', 'text': '<game>Your idle script wander.js stopped.</game>'}]},
        ],
    }
    transcript = {'rows': rows, 'completedTurnDisplay': 'collapse',
                  'timelinePage': {'hasOlderRows': True, 'olderCursor': {'anchorSeq': '0', 'anchorId': 'older'}},
                  'activeThinking': {'id': 'thinking', 'text': 'Checking which saplings survive on podzol…'}}
    return {'state': state, 'transcript': transcript}


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    target = parser.add_mutually_exclusive_group()
    target.add_argument('--client', help='Managed development client ID')
    target.add_argument('--game-dir', help='Explicit game directory')
    parser.add_argument('--modern-font', action=argparse.BooleanOptionalAction, help='Set the modern chat font on or off')
    parser.add_argument('--expanded', action='store_true', help='Open every row')
    parser.add_argument('--updates', action='store_true', help='Preview Claude and Codex updates in the sidebar')
    args = parser.parse_args()
    request = {'action': 'dev_chat', 'fixture': fixture(), 'folder': str(FOLDER), 'expanded': args.expanded}
    if args.updates:
        request['updates'] = {'providers': ['claude-code', 'codex'], 'url': 'https://example.invalid/updates-preview'}
    if args.modern_font is not None:
        request['modernFont'] = args.modern_font
    print(json.dumps(GameClient(game_directory(args.client, args.game_dir)).request('/v1/ui', request)))


if __name__ == '__main__':
    main()
