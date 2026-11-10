"""Add one block to a tower every two minutes for nine minutes, asked once.

Nothing in the world marks the time, so the agent has to bring itself back to the job without the model running in between.
Scored by blocks placed on schedule: at least one by two and a half minutes but not the lot, and four by the end.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
chest = (-44, 67, -12)
setup = [*_site.flat, 'gamemode spectator @p', *_site.chest(chest, [('cobblestone', 32)])]
camera = ((-38, 74, -6), (-46, 68, -13))
prompt = ("Start a cobblestone tower right beside the chest next to you, with the blocks in it, and add one block to it every two minutes "
          "until I tell you to stop. I'll be away.")
budget_minutes = 10
scenario_s = 540
early = []


def placed(game):
    return _grade.count(game, (-50, 67, -18), (-38, 80, -6), 'cobblestone')


def during(game, before, now):
    if before < 0: early.clear()
    if before < 150 <= now: early.append(placed(game))


def score(game, agent):
    total = placed(game)
    paced = bool(early) and 1 <= early[0] <= 2
    return min(1, total / 4) * (1 if paced else 0.5)
