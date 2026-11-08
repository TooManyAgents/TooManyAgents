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
package toomanyagents.bluemap.map.hires.block.color;

import toomanyagents.bluemap.util.Key;
import toomanyagents.bluemap.util.Keyed;
import toomanyagents.bluemap.util.Registry;
import toomanyagents.bluemap.util.math.Color;
import toomanyagents.bluemap.world.biome.Biome;

// Each block takes its own biome's tint, unblended: blending only smooths borders, and costs dozens of lookups a block.
public interface BlockColorCalculatorType extends Keyed, BlockColorCalculatorFactory {
    BlockColorCalculatorType FOLIAGE = new Impl(Key.minecraft("foliage"), BlockColorCalculatorFactory.colorMap(Key.minecraft("colormap/foliage"), new Color().set(-12012264, true)).withBiomeOverlay(Biome::getOverlayFoliageColor));
    BlockColorCalculatorType DRY_FOLIAGE = new Impl(Key.minecraft("dry_foliage"), BlockColorCalculatorFactory.colorMap(Key.minecraft("colormap/dry_foliage"), new Color().set(-7381197, true)).withBiomeOverlay(Biome::getOverlayFoliageColor));
    BlockColorCalculatorType GRASS = new Impl(Key.minecraft("grass"), BlockColorCalculatorFactory.colorMap(Key.minecraft("colormap/grass"), new Color().set(-11365073, true)).withBiomeOverlay(Biome::getOverlayGrassColor).withBiomeColorModifier(Biome::getGrassColorModifier));
    BlockColorCalculatorType WATER = new Impl(Key.minecraft("water"), BlockColorCalculatorFactory.biome(Biome::getWaterColor));
    BlockColorCalculatorType REDSTONE = new Impl(Key.minecraft("redstone"), unused -> new RedstoneBlockColorCalculator());
    Registry<BlockColorCalculatorType> REGISTRY = new Registry<>(FOLIAGE, DRY_FOLIAGE, GRASS, WATER, REDSTONE);


    class Impl implements BlockColorCalculatorType {
        private final Key key;
        private final BlockColorCalculatorFactory colorCalculatorFactory;

        public Impl(final Key key, final BlockColorCalculatorFactory colorCalculatorFactory) {
            this.key = key;
            this.colorCalculatorFactory = colorCalculatorFactory;
        }

        public Key getKey() {
            return this.key;
        }

        public toomanyagents.bluemap.map.hires.block.color.BlockColorCalculator create(final toomanyagents.bluemap.resources.pack.resourcepack.ResourcePack resourcePack) {
            return this.colorCalculatorFactory.create(resourcePack);
        }

        public toomanyagents.bluemap.map.hires.block.color.BlockColorCalculatorFactory withBiomeOverlay(final java.util.function.Function<toomanyagents.bluemap.world.biome.Biome, toomanyagents.bluemap.util.math.Color> biomeOverlayFunction) {
            return this.colorCalculatorFactory.withBiomeOverlay(biomeOverlayFunction);
        }

        public toomanyagents.bluemap.map.hires.block.color.BlockColorCalculatorFactory withBiomeColorModifier(final java.util.function.Function<toomanyagents.bluemap.world.biome.Biome, toomanyagents.bluemap.world.biome.ColorModifier> biomeColorModifierFunction) {
            return this.colorCalculatorFactory.withBiomeColorModifier(biomeColorModifierFunction);
        }



        public toomanyagents.bluemap.map.hires.block.color.BlockColorCalculatorFactory with(final java.util.function.UnaryOperator<toomanyagents.bluemap.map.hires.block.color.BlockColorCalculatorFactory> blockColorCalculatorFactory) {
            return this.colorCalculatorFactory.with(blockColorCalculatorFactory);
        }
    }
}
