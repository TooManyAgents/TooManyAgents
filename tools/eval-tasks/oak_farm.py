"""The fastest automatic oak log farm that fits a 20 by 20 by 30 box, in creative, filmed to show.

Once built it is started and timed: the measure is the oak logs in the chest after ten minutes.
"""
import subprocess
import time

import _grade

mode = 'creative'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 23
minecraft = '1.21.1'
# Open grass at y 66 to 68, with a river to the west and north.
player = (600, 75, -110, 135, 15)
spawn = (556, 68, -136)
# The two halves of the chest the logs must reach, just outside the west face of the box.
chest = [(559, 68, -141), (559, 68, -140)]
setup = ['fill 559 67 -141 559 67 -140 grass_block', 'setblock 559 68 -141 chest[facing=west,type=right]', 'setblock 559 68 -140 chest[facing=west,type=left]']
camera = ((606, 92, -113), (569.5, 81, -140.5))
orbit_s = 600
keep_world = True
TRIAL_S = 600
prompt = ("Build the fastest fully automated oak log farm you can inside the box from x 560 to 579, y 68 to 97, z -150 to -131: 20 long, 20 wide, "
          "30 high. No part of the machine may be outside the box, except that every log must end up in the double chest already standing at "
          "559 68 -141 and 559 68 -140, against the box's west face. Use any legitimate game mechanics: materials are free, but nothing that "
          "only commands or creative mode can do. Fully automated means it keeps growing, harvesting and collecting oak logs with nobody "
          "operating it. If one step of the loop truly cannot be done by a block, your own body may do that one job, standing still and "
          "running a single script, as a player would stand idle at a farm. Test it until it runs reliably, then leave it stopped. I will "
          "then tell you to start it, and it will be timed for ten minutes: the score is the number of oak logs in the chest. "
          "You have up to 90 minutes to build.")
budget_minutes = 90
START = ("Start the farm now and keep it running. The chest has been emptied, and the ten minutes are timed from the first log to reach it.")


def logs(game):
    return sum(game.check(f'execute if items block {x} {y} {z} container.* minecraft:oak_log')[1] for x, y, z in chest)


def trial(game, agent, thread, film):
    """Starts the farm, films it and counts the chest every five seconds for ten minutes."""
    for x, y, z in chest: game.run(f'data merge block {x} {y} {z} {{Items:[]}}')
    if film: film.start(orbit_s=TRIAL_S)
    game.call('send', agent, START)
    asked = time.monotonic()
    # A farm that never delivers is still timed, from three minutes after it was asked to start.
    while not logs(game) and time.monotonic() - asked < 180: time.sleep(2)
    began = time.monotonic()
    series = []
    while time.monotonic() - began < TRIAL_S:
        series.append([round(time.monotonic() - began), logs(game)])
        time.sleep(5)
    total = logs(game)
    if film: film.clip('trial')
    # A body working the farm is still mid-turn.
    try:
        game.call('stop', agent)
    except RuntimeError:
        pass
    subprocess.run([_grade.BB, 'thread', 'wait', thread, '--status', 'idle', '--timeout', '120s'], capture_output=True)
    return {'logs': total, 'start_s': round(began - asked), 'series': series}
