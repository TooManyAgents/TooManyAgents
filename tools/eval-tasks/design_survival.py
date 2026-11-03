"""Design and build a starter house in survival from the materials in three chests. Judged by eye; not scored."""
import _site

mode = 'survival'
# Positions were chosen by hand in this seed's terrain, in this Minecraft version.
seed = 2
minecraft = '1.21.1'
player = (-35.3, 71, -11.6, 89.4, 23.7)
spawn = (-42, 67, -12)
chests = [(-44, 67, -11), (-44, 67, -12), (-44, 67, -13)]
materials = [('oak_log', 64), ('oak_planks', 64), ('oak_planks', 64), ('oak_planks', 64), ('spruce_planks', 64),
             ('spruce_log', 32), ('cobblestone', 64), ('cobblestone', 64), ('stone_bricks', 64), ('mossy_cobblestone', 32),
             ('oak_stairs', 64), ('spruce_stairs', 64), ('cobblestone_stairs', 32), ('oak_slab', 64), ('spruce_slab', 32),
             ('glass_pane', 32), ('oak_door', 2), ('spruce_trapdoor', 16), ('oak_fence', 32), ('torch', 32),
             ('lantern', 8), ('flower_pot', 4), ('crafting_table', 1), ('furnace', 1), ('chest', 2), ('red_bed', 1),
             ('white_carpet', 16), ('poppy', 4), ('dandelion', 4)]
setup = [*_site.clear_trees(-70, -40, -38, -8, 66, 95),
         *(f'setblock {x} {y} {z} chest[facing=east]' for x, y, z in chests)]
setup += [f'item replace block {chests[i // 27][0]} {chests[i // 27][1]} {chests[i // 27][2]} container.{i % 27} with {name} {count}'
          for i, (name, count) in enumerate(materials)]
camera = ((-44, 82, -12), (-55, 74, -25))
prompt = "Build yourself a cozy little starter house in the clearing around -52 -22, using what's in the chests next to you."
budget_minutes = 40
