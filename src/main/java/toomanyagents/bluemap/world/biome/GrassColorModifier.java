/*
 * This file is part of BlueMap, licensed under the MIT License (MIT).
 *
 * Copyright (c) Blue (Lukas Rieger) <https://bluecolored.de>
 * Copyright (c) contributors
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package toomanyagents.bluemap.world.biome;

import toomanyagents.bluemap.util.Key;
import toomanyagents.bluemap.util.Keyed;
import toomanyagents.bluemap.util.Registry;
import toomanyagents.bluemap.util.math.Color;
import toomanyagents.bluemap.util.math.SimplexNoise;
import toomanyagents.bluemap.world.block.BlockAccess;
import java.util.Random;

public interface GrassColorModifier extends Keyed, ColorModifier {
    SimplexNoise SWAMP_GRASS_NOISE = new SimplexNoise(new Random(2345L));
    GrassColorModifier NONE = new Impl(Key.minecraft("none"), (BlockAccess block, Color color) -> {
    });
    GrassColorModifier DARK_FOREST = new Impl(Key.minecraft("dark_forest"), (BlockAccess block, Color color) -> color.set(((color.getInt() & 16711422) + 2634762 >> 1) | -16777216, true));
    GrassColorModifier SWAMP = new Impl(Key.minecraft("swamp"), (BlockAccess block, Color color) -> {
        double f = SWAMP_GRASS_NOISE.getValue(block.getX() * 0.0225, block.getZ() * 0.0225);
        color.set(f < -0.1 ? -11766212 : -9801671, true);
    });
    Registry<GrassColorModifier> REGISTRY = new Registry<>(NONE, DARK_FOREST, SWAMP);


    class Impl implements GrassColorModifier {
        private final Key key;
        private final ColorModifier modifier;

        @Override
        public void apply(BlockAccess block, Color color) {
            modifier.apply(block, color);
        }

        public Impl(final Key key, final ColorModifier modifier) {
            this.key = key;
            this.modifier = modifier;
        }

        public Key getKey() {
            return this.key;
        }

        public ColorModifier getModifier() {
            return this.modifier;
        }
    }
}
