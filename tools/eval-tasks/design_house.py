"""Design and build a small house for a forested hillside, in creative. Judged by eye from the stills and timelapse; not scored."""
import _site

mode = 'creative'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
# The site itself is cleared enough for the camera; the hillside around it stays wooded.
setup = _site.clear_trees(-64, -36, -40, -10, 67, 100)
camera = ((-38, 84, -8), (-52, 72, -22))
prompt = "Design and build yourself a small house that suits the terraced, wooded hillside around -52 -22, at most about 15 blocks across."
budget_minutes = 40
