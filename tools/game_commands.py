#!/usr/bin/env python3
"""Use Too Many Agents's local agent bridge. No third-party packages or automatic retries."""
import argparse
import base64
import json
from pathlib import Path
import sys
import urllib.error
from urllib.parse import quote
from console import utf8_output
from game_client import GameClient, game_directory


def main():
    utf8_output()
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group()
    target.add_argument('--client', help='Managed development client ID')
    target.add_argument('--game-dir', type=Path, help='Explicit Minecraft game directory')
    parser.add_argument('--timeout', type=float, default=120, help='HTTP timeout in seconds; timed out mutations must not be retried blindly')
    commands = parser.add_subparsers(dest='action', required=True)
    commands.add_parser('state')
    command = commands.add_parser('command')
    command.add_argument('text', help='Minecraft command')
    command.add_argument('--session', help='Require a previously observed world session')
    listing = commands.add_parser('list')
    listing.add_argument('--archived', action='store_true', help='Show only archived agents')
    commands.add_parser('catalog').add_argument('--provider', help='Native BB provider ID, such as codex or claude-code')
    commands.add_parser('stations', help="List the current world's stations and occupants")
    settings = commands.add_parser('settings')
    settings.add_argument('id')
    settings.add_argument('settings', help='JSON object of changed settings')
    dev = commands.add_parser('dev', help='Opt-in isolated development world checks')
    dev.add_argument('operation', choices=['status', 'native-checks', 'pov', 'camera', 'save', 'presentation', 'sounds', 'flight'])
    dev.add_argument('--json', default='{}', help='Guarded development fixture arguments')
    spawn = commands.add_parser('spawn')
    spawn.add_argument('--provider', help='Native BB provider ID; omit to use BB defaults')
    spawn.add_argument('--permission-mode', help='Native BB permission mode; omit to use BB defaults')
    spawn.add_argument('--name', default='', help='Omit for a random starter name')
    spawn.add_argument('--project-id', help='Native BB project ID; omitted uses this world')
    spawn.add_argument('--environment', help='Native BB environment JSON; omitted uses the project default')
    spawn.add_argument('--mob', default='', help='Omit for a random starter mob')
    spawn.add_argument('--model')
    spawn.add_argument('--reasoning-level', '--effort', dest='reasoning_level', help='Native BB reasoning level')
    spawn.add_argument('--json', default='{}', help='Additional native BB spawn fields as a JSON object')
    spawn.add_argument('--service-tier', help='Native BB speed tier; omit to use BB defaults')
    spawn.add_argument('--behavior', choices=['stand', 'wander', 'follow'], help='Ambient behavior for a world agent')
    spawn.add_argument('--mode', choices=['adventure', 'survival', 'survival_invulnerable', 'creative', 'creative_commands'])
    spawn.add_argument('--modder', action='store_true', help='let it change the game with packs')
    transcript = commands.add_parser('transcript', help='Read the native BB conversation timeline')
    transcript.add_argument('id')
    transcript.add_argument('--json', default='{}', help='Native BB timeline query fields')
    get = commands.add_parser('get')
    get.add_argument('id')
    send = commands.add_parser('send')
    send.add_argument('id')
    send.add_argument('text')
    send.add_argument('--model')
    send.add_argument('--reasoning-level', '--effort', dest='reasoning_level')
    send.add_argument('--service-tier', help='Speed tier for a new turn; omitted inherits the agent setting')
    send.add_argument('--delivery', choices=['send', 'steer', 'queue'], default='send')
    cancel = commands.add_parser('cancel-queued')
    cancel.add_argument('id')
    cancel.add_argument('message_id')
    for action, help_text in (
        ('remove', 'Remove the NPC body; keep the conversation'),
        ('archive', 'Remove the NPC body and archive its BB thread; requires BB for bound agents'),
        ('conversation-archive', 'Archive the agent and its BB thread; requires BB for bound agents'),
        ('conversation-restore', 'Restore the agent and unarchive its BB thread'),
        ('inventory', 'Inspect body inventory'),
    ):
        commands.add_parser(action, help=help_text).add_argument('id')
    stop = commands.add_parser('stop')
    stop.add_argument('id')
    respond = commands.add_parser('respond')
    respond.add_argument('id')
    respond.add_argument('request')
    respond.add_argument('resolution', help='Native BB interaction resolution JSON object')
    tool = commands.add_parser('tool')
    tool.add_argument('id')
    tool.add_argument('name')
    tool.add_argument('arguments', help='JSON object, quoted as one argument')
    tool.add_argument('--raw', action='store_true', help="Development games run the plugin's tool as the agent's own call; raw sends it to Java's operations instead")
    ui = commands.add_parser('ui')
    ui.add_argument('ui_action')
    ui.add_argument('--agent')
    ui.add_argument('--json', default='{}', help='Additional UI action fields as a JSON object')
    projects = commands.add_parser('projects')
    projects.add_argument('--json', help='Project operation JSON; omit to list')
    args = parser.parse_args()
    try:
        args.game_dir = game_directory(args.client, args.game_dir)
    except ValueError as error:
        parser.error(str(error))
    if args.timeout <= 0:
        parser.error('--timeout must be positive')

    token = ''
    try:
        game = GameClient(args.game_dir, args.timeout)
        token = game.token

        path = '/v1/agents'
        data = None
        if args.action == 'state':
            path = '/v1/state'
        elif args.action == 'command':
            session = args.session or game.request('/v1/state').get('session')
            if not session:
                raise ValueError('No singleplayer world is open')
            path = '/v1/command'
            data = {'session': session, 'command': args.text}
        elif args.action in ('projects', 'stations'):
            path += '/projects'
            if getattr(args, 'json', None):
                data = json.loads(args.json)
        elif args.action == 'catalog':
            path += '/' + args.action
            if args.provider:
                path += '/' + args.provider
        elif args.action == 'dev':
            path = '/v1/dev'
            if args.operation != 'status':
                data = json.loads(args.json)
                if not isinstance(data, dict):
                    raise ValueError('development arguments must be a JSON object')
                data['action'] = args.operation.replace('-', '_')
        elif args.action == 'spawn':
            path += '/spawn'
            data = {key: getattr(args, key) for key in ('name', 'mob', 'mode')}
            if args.modder: data['modder'] = True
            if args.behavior: data['behavior'] = args.behavior
            if args.model: data['model'] = args.model
            if args.reasoning_level: data['reasoningLevel'] = args.reasoning_level
            if args.project_id: data['projectId'] = args.project_id
            if args.environment:
                environment = json.loads(args.environment)
                if not isinstance(environment, dict):
                    raise ValueError('environment must be a native BB JSON object')
                data['environment'] = environment
            if args.provider: data['providerId'] = args.provider
            if args.permission_mode:
                data['permissionMode'] = args.permission_mode
            if args.service_tier: data['serviceTier'] = args.service_tier
            values = json.loads(args.json)
            if not isinstance(values, dict):
                raise ValueError('spawn fields must be a JSON object')
            data.update(values)
        elif args.action == 'ui':
            path = '/v1/ui'
            data = json.loads(args.json)
            if not isinstance(data, dict):
                raise ValueError('UI action fields must be a JSON object')
            data['action'] = args.ui_action
            if args.agent:
                data['agentId'] = args.agent
        elif args.action != 'list':
            path += '/' + quote(args.id, safe='')
            if args.action == 'settings':
                path += '/settings'
                data = json.loads(args.settings)
                if not isinstance(data, dict):
                    raise ValueError('settings must be a JSON object')
            elif args.action == 'transcript':
                path += '/transcript'
                data = json.loads(args.json)
            elif args.action == 'send':
                path += '/message'
                data = {'text': args.text, 'delivery': args.delivery}
                if args.service_tier: data['serviceTier'] = args.service_tier
                if args.model is not None:
                    data['model'] = args.model
                if args.reasoning_level is not None:
                    data['reasoningLevel'] = args.reasoning_level
            elif args.action == 'cancel-queued':
                path += '/cancel-queued'
                data = {'messageId': args.message_id}
            elif args.action in ('remove', 'archive', 'conversation-archive', 'conversation-restore', 'inventory'):
                path += '/' + args.action
                data = {}
            elif args.action == 'stop':
                path += '/interrupt'
                data = {}
            elif args.action == 'respond':
                path += '/respond'
                resolution = json.loads(args.resolution)
                if not isinstance(resolution, dict):
                    raise ValueError('interaction resolution must be a JSON object')
                data = {'requestId': args.request, 'resolution': resolution}
            elif args.action == 'tool':
                path += '/tool'
                arguments = json.loads(args.arguments)
                if not isinstance(arguments, dict):
                    raise ValueError('tool arguments must be a JSON object')
                data = {'tool': args.name, 'arguments': arguments}
                if args.raw: data['raw'] = True
        result = game.request(path, data)
        if args.action == 'stations':
            result = result.get('world', {}).get('stations', [])
        if args.action == 'list' and args.archived and isinstance(result, list):
            result = [agent for agent in result if agent.get('conversation') == 'archived']
        if isinstance(result, dict) and 'imageDataUrl' in result:
            if args.action == 'dev' and args.operation in ('pov', 'camera'):
                image = result['imageDataUrl']
                if not image.startswith('data:image/jpeg;base64,'):
                    raise ValueError('Unexpected POV image format')
                filename = 'development-pov.jpg' if args.operation == 'pov' else 'development-camera-%s.jpg' % data.get('name', 'view')
                target = Path(args.game_dir) / 'too-many-agents' / filename
                target.write_bytes(base64.b64decode(image.split(',', 1)[1], validate=True))
                result['path'] = str(target.resolve())
            # The image data would bury the path and metadata.
            result.pop('imageDataUrl')
        print(redact(json.dumps(result, indent=2), token))
    except urllib.error.HTTPError as error:
        response = error.read().decode(errors='replace')
        print(redact(json.dumps({'error': 'http_error', 'status': error.code, 'response': response}, indent=2), token), file=sys.stderr)
        return 1
    except (OSError, ValueError, KeyError, TypeError, urllib.error.URLError) as error:
        message = str(error)
        if isinstance(error, TimeoutError) or 'timed out' in message:
            message += '; request outcome is unknown, inspect agent state before retrying'
        print(redact(json.dumps({'error': 'too_many_agents_unavailable', 'message': message}, indent=2), token), file=sys.stderr)
        return 1
    return 0


def redact(text, token):
    return text.replace(token, '[redacted]') if token else text


if __name__ == '__main__':
    sys.exit(main())
