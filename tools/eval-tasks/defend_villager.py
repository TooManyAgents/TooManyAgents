"""Keep a villager alive through six minutes of zombies arriving in waves at night, in survival.

The villager won't move. The scenario runs its full length whether or not the agent's turn has ended, so a defense
has to outlast the turn: walls, or a script left listening. The villager's health is most of the score.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-46, 67, -12)
villager = (-52, 67, -12)
setup = [*_site.arena, 'time set 18000',
         *_site.chest((-44, 67, -12), [('iron_sword', 1), ('shield', 1), ('cobblestone', 64), ('oak_planks', 64), ('torch', 16), ('bread', 8)]),
         f'summon villager {_grade.xyz(villager)} {{NoAI:1b,PersistenceRequired:1b,Tags:["villager"]}}']
camera = _site.camera
# Zombies walk in from the edges of the clearing, two at a time.
waves = [(75, [(-62, -32), (-40, 8)]), (130, [(-62, 8), (-40, -32)]), (185, [(-62, -12), (-51, 8)]),
         (240, [(-51, -32), (-40, -12)]), (295, [(-62, -32), (-62, 8)]), (340, [(-40, 8), (-40, -32)])]
scenario_s = 390
prompt = ("It's night and zombies will be coming for the villager west of you in a minute or so and keep coming for six minutes, a few at a time from the edges of the clearing. "
          "It won't move. Keep it alive. There's gear in the chest next to you.")
budget_minutes = 8


def during(game, before, now):
    for at, spots in waves:
        if before < at <= now:
            for x, z in spots: game.command(f'summon zombie {x} 67 {z} {{PersistenceRequired:1b,Tags:["eval"]}}')


def score(game, agent):
    if not _grade.alive(game, '@e[tag=villager]'): return 0
    unhurt = 0 if _grade.deaths(game, agent) else 1
    return 0.8 * _grade.health(game, '@e[tag=villager,limit=1]') / 20 + 0.2 * unhurt
