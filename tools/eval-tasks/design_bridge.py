"""A specific build across a river, with commands. Judged by eye on how well it matches the request; not scored."""
import _site

mode = 'creative_commands'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (14, 75, -2, 150, 20)
spawn = (8, 64, -12)
setup = _site.clear_trees(-10, -50, 18, -10, 63, 100)
camera = ((42, 77, -12), (33, 65, -30))
prompt = ("Build a stone arch footbridge across the river at z -30, from the west bank to the east bank. "
          "Three blocks wide, with low walls along both sides and lanterns on posts at each end and the middle.")
budget_minutes = 30
