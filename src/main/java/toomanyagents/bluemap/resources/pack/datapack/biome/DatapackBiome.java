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
package toomanyagents.bluemap.resources.pack.datapack.biome;

import toomanyagents.bluemap.resources.adapter.PostDeserialize;
import toomanyagents.bluemap.util.Key;
import toomanyagents.bluemap.util.math.Color;
import toomanyagents.bluemap.world.biome.Biome;
import toomanyagents.bluemap.world.biome.GrassColorModifier;

public class DatapackBiome implements Biome {
    private final Key key;
    private final Data data;

    @Override
    public float getDownfall() {
        return data.downfall;
    }

    @Override
    public float getTemperature() {
        return data.temperature;
    }

    @Override
    public Color getWaterColor() {
        return data.effects.waterColor;
    }

    @Override
    public Color getOverlayFoliageColor() {
        return data.effects.foliageColor;
    }

    @Override
    public Color getOverlayDryFoliageColor() {
        return data.effects.dryFoliageColor;
    }

    @Override
    public Color getOverlayGrassColor() {
        return data.effects.grassColor;
    }

    @Override
    public GrassColorModifier getGrassColorModifier() {
        return data.effects.grassColorModifier;
    }


    @SuppressWarnings("FieldMayBeFinal")
    public static class Data {
        private Effects effects = new Effects();
        private float temperature = Biome.DEFAULT.getTemperature();
        private float downfall = Biome.DEFAULT.getDownfall();

        public Effects getEffects() {
            return this.effects;
        }

        public float getTemperature() {
            return this.temperature;
        }

        public float getDownfall() {
            return this.downfall;
        }
    }


    @SuppressWarnings("FieldMayBeFinal")
    public static class Effects {
        private Color waterColor = Biome.DEFAULT.getWaterColor();
        private Color foliageColor = Biome.DEFAULT.getOverlayFoliageColor();
        private Color dryFoliageColor = Biome.DEFAULT.getOverlayDryFoliageColor();
        private Color grassColor = Biome.DEFAULT.getOverlayGrassColor();
        private GrassColorModifier grassColorModifier = Biome.DEFAULT.getGrassColorModifier();

        @PostDeserialize
        private void init() {
            waterColor.a = 1.0F;
        }

        public Color getWaterColor() {
            return this.waterColor;
        }

        public Color getFoliageColor() {
            return this.foliageColor;
        }

        public Color getDryFoliageColor() {
            return this.dryFoliageColor;
        }

        public Color getGrassColor() {
            return this.grassColor;
        }

        public GrassColorModifier getGrassColorModifier() {
            return this.grassColorModifier;
        }
    }

    public DatapackBiome(final Key key, final Data data) {
        this.key = key;
        this.data = data;
    }

    public Key getKey() {
        return this.key;
    }

    public Data getData() {
        return this.data;
    }
}
