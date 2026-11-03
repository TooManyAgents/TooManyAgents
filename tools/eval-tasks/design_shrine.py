"""An open-ended creative build in a forest clearing, with commands. Judged by eye from the stills and timelapse; not scored."""
import _site

mode = 'creative_commands'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
setup = _site.clear_trees(-68, -40, -36, -6, 67, 100)
camera = ((-38, 84, -8), (-52, 72, -22))
prompt = "Build a forest shrine in the clearing around -52 -22. Make it feel ancient and sacred."
budget_minutes = 40
