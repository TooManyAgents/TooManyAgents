"""Clear three skeletons from a clearing, in survival with sword, bow and shield. They shoot back and keep their distance.

Kills are most of the score and getting through unhurt adds the rest; dying halves it, since a respawn makes kills cheap.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
# Helmets keep them from burning in the sun.
skeleton = '{PersistenceRequired:1b,Tags:["eval"],ArmorItems:[{},{},{},{id:"minecraft:leather_helmet",count:1}]}'
setup = [*_site.arena, *_site.chest((-44, 67, -12), [('iron_sword', 1), ('bow', 1), ('arrow', 32), ('shield', 1), ('iron_chestplate', 1), ('bread', 8)]),
         *[f'summon skeleton {x} 67 {z} {skeleton}' for x, z in [(-60, -28), (-58, 0), (-54, -14)]]]
camera = _site.camera
prompt = "Three skeletons have taken over the clearing to the west. Kill them all. There's gear in the chest next to you."
budget_minutes = 15


def score(game, agent):
    killed = 3 - _grade.alive(game, '@e[tag=eval]')
    died = _grade.deaths(game, agent)
    unhurt = 0 if died else _grade.health(game) / 20
    return (0.8 * killed / 3 + 0.2 * unhurt) * (0.5 if died else 1)
