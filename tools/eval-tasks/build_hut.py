"""Build a small cabin from a vanilla structure file, in creative, where its corner is given."""
import _plans

mode = 'creative'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
origin = (-53, 67, -23)
plan = _plans.hut()
# A cleared, level site with room around the cabin.
setup = ['fill -56 67 -26 -46 82 -16 air', 'fill -56 66 -26 -46 66 -16 grass_block']
files = {'hut.nbt': _plans.structure(plan)}
# Eye and target for the timelapse: from the southeast, over the start and the site.
camera = ((-44.5, 73.5, -15.5), (-50.5, 68.5, -20.5))
prompt = f"Build the cabin in hut.nbt (in your working folder) with its lowest corner at {origin[0]} {origin[1]} {origin[2]}, facing the way it does in the file."
budget_minutes = 25


def score(game, agent):
    return _plans.score(game, origin, plan)
