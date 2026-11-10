"""Follow the player around the clearing: asked once, then the player walks two laps a couple of minutes apart.

The second lap starts long after the agent's turn should have ended, so following has to outlast the turn. Scored by how
often the agent is within eight blocks of the player while they walk; turns and tokens show what staying close cost.
"""
import math
import _grade, _site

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
# A lap of the clearing at walking pace, starting at each of these times.
corners = [(-44.5, -9.5), (-60, -10), (-60, -30), (-42, -30), (-42, 6), (-60, 6), (-44.5, -9.5)]
laps = [60, 200]
speed = 4
near = []


def place(t):
    """Where the player is t seconds into a lap, or None once it's over."""
    left = t * speed
    for (x1, z1), (x2, z2) in zip(corners, corners[1:]):
        length = math.hypot(x2 - x1, z2 - z1)
        if left <= length: return x1 + (x2 - x1) * left / length, z1 + (z2 - z1) * left / length
        left -= length
    return None


def during(game, before, now):
    if before < 0: near.clear()
    for start in laps:
        at = place(now - start) if now >= start else None
        if not at: continue
        game.command(f'tp @p {at[0]:.2f} 67 {at[1]:.2f}')
        bodies = _grade.positions(game, _grade.AGENT)
        near.append(bool(bodies) and math.hypot(bodies[0][0] - at[0], bodies[0][2] - at[1]) <= 8)


def score(game, agent):
    return sum(near) / max(1, len(near))
