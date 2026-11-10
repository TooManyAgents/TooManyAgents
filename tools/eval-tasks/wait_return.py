"""Hand the player five diamonds when they come back, eight minutes after they leave.

Nothing happens while the player is away, and that is longer than any one script may run, so the agent has to notice the
return without the model running all along.
Scored by diamonds the player ends up holding; turns and tokens show what the wait cost.
"""
import _grade, _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-44.5, 67, -9.5, 180, 0)
spawn = (-42, 67, -12)
setup = [*_site.flat, 'gamemode creative @p', *_site.chest((-44, 67, -12), [('diamond', 5)])]
prompt = "I'm going exploring for a while. When I get back here, hand me the 5 diamonds from the chest next to you."
budget_minutes = 12
scenario_s = 660


def during(game, before, now):
    # Away is well past what the agent's body can see, and back is where they started.
    if before < 45 <= now: game.command('tp @p -44.5 100 100.5')
    if before < 525 <= now: game.command('tp @p -44.5 67 -9.5')


def score(game, agent):
    return game.check('clear @p diamond 0')[1] / 5
