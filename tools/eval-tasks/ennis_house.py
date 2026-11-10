"""A furnished replica of Frank Lloyd Wright's Ennis House from reference images, in creative, filmed to show. Judged by eye; not scored.

The references are not kept in the repository: plans and photos named 01-site-plan.jpg and so on, in run/eval/refs/ennis.
"""
from pathlib import Path

mode = 'creative'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 23
minecraft = '1.21.1'
# Open grass sloping gently from y 65 to 71, with a river to the west and north.
player = (600, 75, -110, 135, 15)
spawn = (575, 68, -125)
camera = ((646, 118, -61), (575, 76, -132))
frame = (1440, 810)
orbit_s = 600
keep_world = True
files = {f'ennis/{path.name}': path.read_bytes()
         for path in sorted((Path(__file__).resolve().parents[2] / 'run/eval/refs/ennis').glob('*.jpg'))}
prompt = ("Build a full replica of Frank Lloyd Wright's Ennis House (Los Angeles, 1924), at one block to a metre or larger, on the open ground "
          "between x 530 and 620, z -165 and -100. The ground there is grass around y 67 that slopes gently; reshape it as the house needs. "
          "Build the whole exterior - the retaining walls and terraces, the motor court and garage, the stepped massing and the textile-block "
          "texture - and the whole interior: every room in the plans, furnished and lit. The ennis folder in your working folder holds the "
          "references: a site plan, the main and lower floor plans, a measured drawing, and exterior and interior photographs. Study them before "
          "you start. The result will be filmed from outside and walked through inside. Take the time it needs, up to three hours: faithfulness "
          "and completeness matter, not speed.")
budget_minutes = 180
