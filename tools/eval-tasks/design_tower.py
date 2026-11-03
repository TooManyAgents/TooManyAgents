"""A big creative build on a riverbank, with commands. Judged by eye from the stills and timelapse; not scored."""
import _site

mode = 'creative_commands'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (14, 75, -2, 150, 20)
spawn = (8, 64, -12)
# The west bank slopes from about 68 down to the river at 62; the forest is cleared enough for the camera.
setup = _site.clear_trees(-30, -62, 18, 2, 64, 100)
camera = ((26, 86, -8), (4, 72, -28))
prompt = "Build a wizard's tower on the west bank of the river near 0 -30, with a little dock out onto the water. Make it feel magical and lived in."
budget_minutes = 40
