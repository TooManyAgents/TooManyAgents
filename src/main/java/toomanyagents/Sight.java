package toomanyagents;

import java.util.function.Function;
import java.util.stream.IntStream;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import toomanyagents.bluemap.world.BlockState;

/**
 * Finds the blocks a picture can show, so only those are meshed. One ray goes through each pixel's center, which is
 * where the rasterizer samples, and marks every block it passes up to the first full opaque cube, or the first solid
 * texel of a cutout cube like leaves. Blocks no ray reaches cannot color any pixel.
 */
final class Sight {
    private Sight() {}

    /** A block drawn as one plain full cube, with its faces' textures: down, up, north, south, west, east. */
    record Cube(Raster.Texture[] faces) {}

    private static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5;
    // How far around a hit a cutout texture must be solid, in texture coordinates, so the rasterizer's rounding can't find a hole there.
    private static final double MARGIN = 0.01;

    /**
     * Marks what each pixel's ray reaches in the copy, and returns which pixels' rays stopped at a surface. The matrix is
     * eye-relative. Cubes says which blocks are plain cubes, or null. A camera inside opaque blocks sees out of them, as
     * all their faces turn away from it, unless a cut fills them.
     */
    static boolean[] cast(WorldCopy world, Function<BlockState, Cube> cubes, Matrix4f matrix, Vec3 eye, int width, int height, boolean cut) {
        var stopped = new boolean[width * height];
        var inverse = new Matrix4f(matrix).invert();
        // Points on the near and far planes are affine in the pixel's position, so each is a blend of three corners.
        Vector3f near = corner(inverse, -1, 1, -1), nearRight = corner(inverse, 1, 1, -1).sub(near), nearDown = corner(inverse, -1, -1, -1).sub(near);
        Vector3f far = corner(inverse, -1, 1, 1), farRight = corner(inverse, 1, 1, 1).sub(far), farDown = corner(inverse, -1, -1, 1).sub(far);
        int baseX = (int) Math.floor(eye.x), baseY = (int) Math.floor(eye.y), baseZ = (int) Math.floor(eye.z);
        double offX = eye.x - baseX, offY = eye.y - baseY, offZ = eye.z - baseZ;
        // The copy's bounds, down to the sections that have blocks, relative to the whole block under the eye like the rays.
        int lowest = world.sections, highest = -1;
        for (int cx = world.minChunkX; cx < world.minChunkX + world.chunksX; cx++) for (int cz = world.minChunkZ; cz < world.minChunkZ + world.chunksZ; cz++) {
            var column = world.column(cx, cz);
            if (column != null) for (int section = 0; section < world.sections; section++) if (column.states[section] != null) {
                lowest = Math.min(lowest, section);
                highest = Math.max(highest, section);
            }
        }
        if (highest < 0) return stopped;
        double minX = world.minChunkX * 16 - baseX, maxX = (world.minChunkX + world.chunksX) * 16 - baseX;
        double minY = world.minY + lowest * 16 - baseY, maxY = world.minY + (highest + 1) * 16 - baseY;
        double minZ = world.minChunkZ * 16 - baseZ, maxZ = (world.minChunkZ + world.chunksZ) * 16 - baseZ;
        var clearance = clearance(world);
        // Rays that start outside the envelope of the blocks skip to where they first meet it, drawn ahead like any mesh.
        float[] envelope = world.tops == null ? null : Raster.depth(envelope(world, eye), matrix, width, height);
        int[] around = world.tops == null ? null : around(world);
        IntStream.range(0, height).parallel().forEach(row -> {
            var ray = new Ray(world, clearance, cubes, baseX, baseY, baseZ, !cut);
            var hit = new Vector3f();
            float v = (row + 0.5F) / height;
            for (int column = 0; column < width; column++) {
                float u = (column + 0.5F) / width;
                double ax = near.x + nearRight.x * u + nearDown.x * v + offX, ay = near.y + nearRight.y * u + nearDown.y * v + offY;
                double az = near.z + nearRight.z * u + nearDown.z * v + offZ;
                double dx = far.x + farRight.x * u + farDown.x * v + offX - ax, dy = far.y + farRight.y * u + farDown.y * v + offY - ay;
                double dz = far.z + farRight.z * u + farDown.z * v + offZ - az;
                // The part of the ray inside the copy, as fractions of the way from near to far.
                ray.start = 0;
                ray.end = 1;
                if (!ray.clip(ax, dx, minX, maxX) || !ray.clip(ay, dy, minY, maxY) || !ray.clip(az, dz, minZ, maxZ)) continue;
                if (envelope != null && !within(world, around, ax + dx * ray.start + baseX, ay + dy * ray.start + baseY, az + dz * ray.start + baseZ)) {
                    float depth = envelope[row * width + column];
                    // Outside the envelope and never meeting it, the ray meets no block.
                    if (depth == Float.POSITIVE_INFINITY) continue;
                    inverse.transformProject(u * 2 - 1, 1 - v * 2, depth, hit);
                    double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    double meets = ((hit.x + offX - ax) * dx + (hit.y + offY - ay) * dy + (hit.z + offZ - az) * dz) / (length * length);
                    // Half a block early, against rounding.
                    ray.start = Math.max(ray.start, meets - 0.5 / length);
                }
                stopped[row * width + column] = ray.march(ax, ay, az, dx, dy, dz);
            }
        });
        return stopped;
    }

    /** Every 4 by 4 group of columns that has blocks, as a box from the bottom of the world to its highest block, outer faces only. */
    private static Raster.Mesh envelope(WorldCopy world, Vec3 eye) {
        var quads = new Raster.Quads();
        int groupsX = world.chunksX * 4, groupsZ = world.chunksZ * 4;
        float bottom = (float) (world.minY - eye.y);
        for (int gx = 0; gx < groupsX; gx++) for (int gz = 0; gz < groupsZ; gz++) {
            int top = top(world, gx, gz);
            if (top < world.minY) continue;
            float x = (float) ((world.minChunkX * 4 + gx) * 4 - eye.x), z = (float) ((world.minChunkZ * 4 + gz) * 4 - eye.z), y = (float) (top + 1 - eye.y);
            float x1 = x + 4, z1 = z + 4;
            quads.add(0, 0, 0, new float[] {x, y, z}, new float[] {x, y, z1}, new float[] {x1, y, z1}, new float[] {x1, y, z});
            // Sides only where the neighbor is lower; the rest is inside the envelope.
            float north = side(world, gx, gz - 1, top, eye), south = side(world, gx, gz + 1, top, eye);
            float west = side(world, gx - 1, gz, top, eye), east = side(world, gx + 1, gz, top, eye);
            if (north < y) quads.add(0, 0, 0, new float[] {x, north, z}, new float[] {x, y, z}, new float[] {x1, y, z}, new float[] {x1, north, z});
            if (south < y) quads.add(0, 0, 0, new float[] {x, south, z1}, new float[] {x1, south, z1}, new float[] {x1, y, z1}, new float[] {x, y, z1});
            if (west < y) quads.add(0, 0, 0, new float[] {x, west, z}, new float[] {x, west, z1}, new float[] {x, y, z1}, new float[] {x, y, z});
            if (east < y) quads.add(0, 0, 0, new float[] {x1, east, z}, new float[] {x1, y, z}, new float[] {x1, y, z1}, new float[] {x1, east, z1});
        }
        return quads.mesh(Raster.CULL);
    }

    /** Where a group's side starts, eye-relative: above its neighbor's highest block, or the bottom of the world past the copy. */
    private static float side(WorldCopy world, int gx, int gz, int top, Vec3 eye) {
        return (float) (Math.max(world.minY, top(world, gx, gz) + 1) - eye.y);
    }

    /** The highest block in a group, by its place in the copy; below the world outside it. */
    private static int top(WorldCopy world, int gx, int gz) {
        if (gx < 0 || gz < 0 || gx >= world.chunksX * 4 || gz >= world.chunksZ * 4) return world.minY - 1;
        return world.tops[((gx >> 2) * world.chunksZ + (gz >> 2)) * 16 + (gz & 3) * 4 + (gx & 3)];
    }

    /** The highest block in each group and the eight around it, by group x, then z. */
    private static int[] around(WorldCopy world) {
        int groupsX = world.chunksX * 4, groupsZ = world.chunksZ * 4;
        var around = new int[groupsX * groupsZ];
        for (int gx = 0; gx < groupsX; gx++) for (int gz = 0; gz < groupsZ; gz++) {
            int top = world.minY - 1;
            for (int nx = -1; nx <= 1; nx++) for (int nz = -1; nz <= 1; nz++) top = Math.max(top, top(world, gx + nx, gz + nz));
            around[gx * groupsZ + gz] = top;
        }
        return around;
    }

    /** Whether a point is in the envelope or near enough that drawing it could miss where a ray from there meets it. */
    private static boolean within(WorldCopy world, int[] around, double x, double y, double z) {
        int gx = (int) Math.floor(x / 4) - world.minChunkX * 4, gz = (int) Math.floor(z / 4) - world.minChunkZ * 4;
        if (gx < 0 || gz < 0 || gx >= world.chunksX * 4 || gz >= world.chunksZ * 4) return false;
        return y < around[gx * world.chunksZ * 4 + gz] + 1.5;
    }

    /**
     * For each section of the copy, how many sections away the nearest one with blocks is, counting the largest step along
     * any axis, so every section nearer than that is empty; 0 for sections with blocks. By chunk x, then z, then section.
     */
    private static byte[] clearance(WorldCopy world) {
        int nx = world.chunksX, nz = world.chunksZ, ny = world.sections;
        var distance = new int[nx * nz * ny];
        for (int x = 0; x < nx; x++) for (int z = 0; z < nz; z++) {
            var column = world.column(world.minChunkX + x, world.minChunkZ + z);
            for (int y = 0; y < ny; y++) distance[(x * nz + z) * ny + y] = column != null && column.states[y] != null ? 0 : Byte.MAX_VALUE;
        }
        // This distance comes apart by axis: along each in turn, a cell's is the least of max(cells apart, that cell's).
        pass(distance, nx, nz * ny, IntStream.range(0, nz * ny).toArray());
        pass(distance, nz, ny, IntStream.range(0, nx * nz * ny).filter(i -> i / ny % nz == 0).toArray());
        pass(distance, ny, 1, IntStream.range(0, nx * nz).map(i -> i * ny).toArray());
        var clearance = new byte[distance.length];
        for (int i = 0; i < distance.length; i++) clearance[i] = (byte) distance[i];
        return clearance;
    }

    /** One axis of the clearance: each line of count cells, stride apart, from each start. */
    private static void pass(int[] distance, int count, int stride, int[] starts) {
        var line = new int[count];
        for (int start : starts) {
            for (int i = 0; i < count; i++) line[i] = distance[start + i * stride];
            for (int i = 0; i < count; i++) {
                int least = line[i];
                for (int j = 0; j < count; j++) least = Math.min(least, Math.max(Math.abs(i - j), line[j]));
                distance[start + i * stride] = least;
            }
        }
    }

    private static Vector3f corner(Matrix4f inverse, float x, float y, float z) {
        return inverse.transformProject(new Vector3f(x, y, z));
    }

    /** One ray at a time, stepping block by block and jumping over empty bricks, octants and clear cubes of sections. Positions are relative to base. */
    private static final class Ray {
        private final WorldCopy world;
        private final byte[] clearance;
        private final Function<BlockState, Cube> cubes;
        private final int baseX, baseY, baseZ;
        private final boolean throughStart;
        double start, end;
        private double ax, ay, az, dx, dy, dz, nextX, nextY, nextZ, inverseX, inverseY, inverseZ, stepX, stepY, stepZ;
        private int x, y, z;
        // The face the ray came into this block through, or -1 if unknown, and how far along the ray that was.
        private int entered;
        private double enteredAt;
        // Whether the block before this one was empty, so nothing could have culled the face between them.
        private boolean open;
        // Whether every block since the start has been opaque, and the ray passes through such blocks.
        private boolean buried;
        private BlockState lastState;
        private Cube lastCube;

        Ray(WorldCopy world, byte[] clearance, Function<BlockState, Cube> cubes, int baseX, int baseY, int baseZ, boolean throughStart) {
            this.world = world;
            this.throughStart = throughStart;
            this.clearance = clearance;
            this.cubes = cubes;
            this.baseX = baseX;
            this.baseY = baseY;
            this.baseZ = baseZ;
        }

        /** Narrows the span to one slab of the box; false when nothing is left. */
        boolean clip(double from, double delta, double min, double max) {
            if (Math.abs(delta) < 1e-12) return from >= min && from <= max;
            double a = (min - from) / delta, b = (max - from) / delta;
            start = Math.max(start, Math.min(a, b));
            end = Math.min(end, Math.max(a, b));
            return start <= end;
        }

        /** Marks each block the ray enters, until a full opaque cube or the end; true if it stopped at one. */
        boolean march(double ax, double ay, double az, double dx, double dy, double dz) {
            this.ax = ax; this.ay = ay; this.az = az;
            this.dx = dx; this.dy = dy; this.dz = dz;
            // How far along the ray one block is on each axis; zero along an axis it never moves on.
            inverseX = dx == 0 ? 0 : 1 / dx; inverseY = dy == 0 ? 0 : 1 / dy; inverseZ = dz == 0 ? 0 : 1 / dz;
            stepX = Math.abs(inverseX); stepY = Math.abs(inverseY); stepZ = Math.abs(inverseZ);
            enter(floor(ax + dx * start), floor(ay + dy * start), floor(az + dz * start));
            entered = -1;
            open = false;
            // Only a ray from the camera itself, not one that comes into the copy from outside or skips ahead to it.
            buried = throughStart && start == 0;
            WorldCopy.Column column = null;
            int columnX = Integer.MIN_VALUE, columnZ = Integer.MIN_VALUE;
            while (true) {
                int wx = x + baseX, wy = y + baseY, wz = z + baseZ;
                if (wx >> 4 != columnX || wz >> 4 != columnZ) {
                    columnX = wx >> 4;
                    columnZ = wz >> 4;
                    column = world.column(columnX, columnZ);
                }
                int section = (wy - world.minY) >> 4;
                var blocks = column != null && section >= 0 && section < world.sections ? column.section(section) : null;
                if (blocks == null) {
                    // Every section nearer than the nearest with blocks is empty, so the ray jumps the cube of them around this one.
                    int gx = columnX - world.minChunkX, gz = columnZ - world.minChunkZ;
                    int reach = gx < 0 || gz < 0 || gx >= world.chunksX || gz >= world.chunksZ || section < 0 || section >= world.sections ? 0
                        : clearance[(gx * world.chunksZ + gz) * world.sections + section] - 1;
                    if (!leave(((columnX - reach) << 4) - baseX, world.minY + ((section - reach) << 4) - baseY, ((columnZ - reach) << 4) - baseZ, (2 * reach + 1) * 16)) return false;
                    continue;
                }
                if ((blocks.octants() & 1 << ((wy & 8) >> 1 | (wz & 8) >> 2 | (wx & 8) >> 3)) == 0) {
                    if (!leave(8)) return false;
                    continue;
                }
                if ((blocks.bricks() & 1L << ((wy & 12) << 2 | wz & 12 | (wx & 12) >> 2)) == 0) {
                    if (!leave(4)) return false;
                    continue;
                }
                int index = (wy & 15) << 8 | (wz & 15) << 4 | wx & 15;
                long bit = 1L << index;
                if (buried && (blocks.opaque()[index >> 6] & bit) != 0) {
                    if (!step()) return false;
                    continue;
                }
                buried = false;
                if ((blocks.filled()[index >> 6] & bit) != 0) {
                    column.see(section, index);
                    if ((blocks.opaque()[index >> 6] & bit) != 0) return true;
                    if (open && entered >= 0 && solid(blocks.states()[index])) return true;
                    open = false;
                } else open = true;
                if (!step()) return false;
            }
        }

        /** Moves into the next block along the ray; false past the end. */
        private boolean step() {
            if (nextX < nextY && nextX < nextZ) {
                if (nextX > end) return false;
                x += dx > 0 ? 1 : -1;
                entered = dx > 0 ? WEST : EAST;
                enteredAt = nextX;
                nextX += stepX;
            } else if (nextY < nextZ) {
                if (nextY > end) return false;
                y += dy > 0 ? 1 : -1;
                entered = dy > 0 ? DOWN : UP;
                enteredAt = nextY;
                nextY += stepY;
            } else {
                if (nextZ > end) return false;
                z += dz > 0 ? 1 : -1;
                entered = dz > 0 ? NORTH : SOUTH;
                enteredAt = nextZ;
                nextZ += stepZ;
            }
            return true;
        }

        /** Whether the ray meets a solid texel where it came into a plain cube, which the rasterizer draws there. */
        private boolean solid(BlockState state) {
            if (state != lastState) { lastState = state; lastCube = cubes.apply(state); }
            if (lastCube == null) return false;
            // Where on the face it came in, from 0 to 1 across the block.
            double fx = ax + dx * enteredAt - x, fy = ay + dy * enteredAt - y, fz = az + dz * enteredAt - z;
            // Each face's texture runs as BlueMap lays out a full cube's default UVs.
            double u, v;
            switch (entered) {
                case DOWN -> { u = fx; v = 1 - fz; }
                case UP -> { u = fx; v = fz; }
                case NORTH -> { u = 1 - fx; v = 1 - fy; }
                case SOUTH -> { u = fx; v = 1 - fy; }
                case WEST -> { u = fz; v = 1 - fy; }
                default -> { u = 1 - fz; v = 1 - fy; }
            }
            var texture = lastCube.faces()[entered];
            for (int corner = 0; corner < 4; corner++) {
                double cu = u + ((corner & 1) == 0 ? -MARGIN : MARGIN), cv = v + ((corner & 2) == 0 ? -MARGIN : MARGIN);
                int tx = Math.floorMod(floor(cu * texture.width()), texture.width()), ty = Math.floorMod(floor(cv * texture.frameHeight()), texture.frameHeight());
                // The rasterizer skips texels this clear.
                if (texture.argb()[ty * texture.width() + tx] >>> 24 <= 2) return false;
            }
            return true;
        }

        /** Jumps past the empty aligned cube of this size around the current block; false past the end. */
        private boolean leave(int size) {
            int mask = -size;
            return leave(((x + baseX) & mask) - baseX, ((y + baseY - world.minY) & mask) + world.minY - baseY, ((z + baseZ) & mask) - baseZ, size);
        }

        /** Jumps past the empty cube of this size and lowest corner, which holds the current block; false past the end. */
        private boolean leave(int cubeX, int cubeY, int cubeZ, int size) {
            double exitX = exit(ax, inverseX, cubeX, size), exitY = exit(ay, inverseY, cubeY, size), exitZ = exit(az, inverseZ, cubeZ, size);
            double exit = Math.min(exitX, Math.min(exitY, exitZ));
            if (exit > end) return false;
            // Across a corner or edge, the face it came in through is ambiguous.
            boolean onX = exitX == exit, onY = exitY == exit, onZ = exitZ == exit;
            entered = onX && !onY && !onZ ? (dx > 0 ? WEST : EAST) : onY && !onX && !onZ ? (dy > 0 ? DOWN : UP) : onZ && !onX && !onY ? (dz > 0 ? NORTH : SOUTH) : -1;
            enteredAt = exit;
            open = true;
            buried = false;
            enter(exitX == exit ? cubeX + (dx > 0 ? size : -1) : Math.clamp(floor(ax + dx * exit), cubeX, cubeX + size - 1),
                exitY == exit ? cubeY + (dy > 0 ? size : -1) : Math.clamp(floor(ay + dy * exit), cubeY, cubeY + size - 1),
                exitZ == exit ? cubeZ + (dz > 0 ? size : -1) : Math.clamp(floor(az + dz * exit), cubeZ, cubeZ + size - 1));
            return true;
        }

        private static double exit(double from, double inverse, int low, int size) {
            return inverse > 0 ? (low + size - from) * inverse : inverse < 0 ? (low - from) * inverse : Double.POSITIVE_INFINITY;
        }

        /** Math.floor for the small numbers here, without its slow path. */
        private static int floor(double value) {
            int whole = (int) value;
            return value < whole ? whole - 1 : whole;
        }

        private void enter(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
            nextX = dx == 0 ? Double.POSITIVE_INFINITY : (dx > 0 ? x + 1 - ax : ax - x) * stepX;
            nextY = dy == 0 ? Double.POSITIVE_INFINITY : (dy > 0 ? y + 1 - ay : ay - y) * stepY;
            nextZ = dz == 0 ? Double.POSITIVE_INFINITY : (dz > 0 ? z + 1 - az : az - z) * stepZ;
        }
    }
}
