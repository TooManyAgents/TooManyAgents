"""Setup for design tasks: forest sites cleared enough for the camera to see the build."""


def clear_trees(x1, z1, x2, z2, y1, y2):
    """Commands that remove logs and leaves in the box, in slices under the fill limit."""
    lines = []
    step = max(1, 32768 // ((x2 - x1 + 1) * (z2 - z1 + 1)))
    for y in range(y1, y2 + 1, step):
        top = min(y2, y + step - 1)
        for kind in ('#minecraft:logs', '#minecraft:leaves', 'minecraft:vine'):
            lines.append(f'fill {x1} {y} {z1} {x2} {top} {z2} air replace {kind}')
    return lines


# The forest west of the usual spawn, cleared to grass at y 66: room for a task's own setup.
flat = ['fill -62 67 -32 -40 90 8 air', 'fill -62 66 -32 -40 66 8 grass_block']
