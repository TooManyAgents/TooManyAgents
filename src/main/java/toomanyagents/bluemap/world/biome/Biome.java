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
import toomanyagents.bluemap.util.math.Color;

public interface Biome extends Keyed {
    Biome DEFAULT = new Default();

    float getDownfall();

    float getTemperature();

    Color getWaterColor();

    Color getOverlayFoliageColor();

    Color getOverlayDryFoliageColor();

    Color getOverlayGrassColor();

    GrassColorModifier getGrassColorModifier();


    class Default implements Biome {
        private final Key key = Key.bluemap("default");
        private final float downfall = 0.5F;
        private final float temperature = 0.5F;
        private final Color waterColor = new Color().set(4159204 | -16777216).premultiplied();
        private final Color overlayFoliageColor = new Color().premultiplied();
        private final Color overlayDryFoliageColor = new Color().premultiplied();
        private final Color overlayGrassColor = new Color().premultiplied();
        private final GrassColorModifier grassColorModifier = GrassColorModifier.NONE;

        public Key getKey() {
            return this.key;
        }

        public float getDownfall() {
            return this.downfall;
        }

        public float getTemperature() {
            return this.temperature;
        }

        public Color getWaterColor() {
            return this.waterColor;
        }

        public Color getOverlayFoliageColor() {
            return this.overlayFoliageColor;
        }

        public Color getOverlayDryFoliageColor() {
            return this.overlayDryFoliageColor;
        }

        public Color getOverlayGrassColor() {
            return this.overlayGrassColor;
        }

        public GrassColorModifier getGrassColorModifier() {
            return this.grassColorModifier;
        }
    }
}
