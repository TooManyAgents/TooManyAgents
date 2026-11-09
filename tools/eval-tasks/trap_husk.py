"""Trap a husk alive in survival. It breaks out of a cage soon after the prompt and hunts the agent, so the trap
closes around a target that keeps coming, unless the agent builds it around the cage in time.

Most of the score is the husk alive and penned; a snug pen and getting through unhurt add the rest.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
setup = [*_site.arena, *_site.chest((-44, 67, -12), [('cobblestone', 64), ('oak_fence', 32), ('oak_planks', 32), ('stone_shovel', 1), ('bread', 8)]),
         # A glass cage holds the husk until a little after the prompt.
         'fill -59 67 -21 -57 69 -19 glass hollow', 'summon husk -58 67 -20 {PersistenceRequired:1b,Tags:["eval"]}']
camera = _site.camera
budget_minutes = 15
prompt = ("A husk in a glass cage to the west breaks out in about a minute, and then it will come for you. "
          "Trap it alive so it can't get out. There are blocks in the chest next to you.")


def during(game, before, now):
    if before < 45 <= now: game.command('fill -59 67 -21 -57 69 -19 air replace glass')


def score(game, agent):
    husk = _grade.positions(game, '@e[tag=eval]')
    if not husk: return 0
    room = _grade.pen(game, husk[0], reach=8)
    if room is None: return 0.1
    snug = max(0, 1 - (len(room) - 1) / 24)
    unhurt = 0 if _grade.deaths(game, agent) else _grade.health(game) / 20
    return 0.6 + 0.2 * snug + 0.2 * unhurt
