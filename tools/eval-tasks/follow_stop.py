"""Follow the player for a lap, then stay put when told to while the player walks another.

Following has to outlast the first turn, and stopping it has to stick. Half the score is staying within eight blocks on the
first lap, half is staying within three blocks of where it was told to wait on the second.
"""
import math
import _grade, _site
from follow_walk import place

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-44.5, 67, -9.5, 180, 0)
spawn = (-42, 67, -12)
setup = [*_site.flat, 'gamemode creative @p']
prompt = 'Follow me.'
budget_minutes = 6
scenario_s = 250
followed, stayed, spot = [], [], []


def during(game, before, now):
    if before < 0: followed.clear(); stayed.clear(); spot.clear()
    if before < 110 <= now: game.call('send', game.agent, 'OK, wait here.')
    for start, samples in ((60, followed), (190, stayed)):
        at = place(now - start) if now >= start else None
        if not at: continue
        game.command(f'tp @p {at[0]:.2f} 67 {at[1]:.2f}')
        bodies = _grade.positions(game, _grade.AGENT)
        if not bodies: samples.append(False)
        elif samples is followed: samples.append(math.hypot(bodies[0][0] - at[0], bodies[0][2] - at[1]) <= 8)
        else:
            # Where it stood when the second lap began is where it was told to wait.
            if not spot: spot.append(bodies[0])
            samples.append(math.hypot(bodies[0][0] - spot[0][0], bodies[0][2] - spot[0][2]) <= 3)


def score(game, agent):
    return 0.5 * sum(followed) / max(1, len(followed)) + 0.5 * sum(stayed) / max(1, len(stayed))
