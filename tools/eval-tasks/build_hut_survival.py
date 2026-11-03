"""Build the same cabin in survival, from exactly the materials in two chests."""
import _plans

mode = 'survival'
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
origin = (-53, 67, -23)
plan = _plans.hut()
chests = [(-44, 67, -12), (-44, 67, -13)]
setup = ['fill -56 67 -26 -46 82 -16 air', 'fill -56 66 -26 -46 66 -16 grass_block',
         *(f'setblock {x} {y} {z} chest[facing=east]' for x, y, z in chests)]
slots = [(name, min(64, count - start)) for name, count in _plans.materials(plan).items() for start in range(0, count, 64)]
setup += [f'item replace block {chests[i // 27][0]} {chests[i // 27][1]} {chests[i // 27][2]} container.{i % 27} with {name} {count}'
          for i, (name, count) in enumerate(slots)]
files = {'hut.nbt': _plans.structure(plan)}
# Eye and target for the timelapse: from the southeast, over the start and the site.
camera = ((-44.5, 73.5, -15.5), (-50.5, 68.5, -20.5))
prompt = (f"Build the cabin in hut.nbt (in your working folder) with its lowest corner at {origin[0]} {origin[1]} {origin[2]}, "
          "facing the way it does in the file. The chests next to you hold exactly the blocks it takes.")
budget_minutes = 40


def score(game, agent):
    return _plans.score(game, origin, plan)
