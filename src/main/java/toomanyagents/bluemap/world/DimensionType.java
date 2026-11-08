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
package toomanyagents.bluemap.world;

public interface DimensionType {
    DimensionType OVERWORLD = new Builtin(true, false, 0.0F, -64, 384, null, 1.0);
    DimensionType OVERWORLD_CAVES = new Builtin(true, true, 0, -64, 384, null, 1.0);
    DimensionType NETHER = new Builtin(false, true, 0.1F, 0, 256, 6000L, 8.0);
    DimensionType END = new Builtin(true, false, 0, 0, 256, 18000L, 1.0);

    boolean hasSkylight();

    boolean hasCeiling();

    float getAmbientLight();

    int getMinY();

    int getHeight();

    Long getFixedTime();

    double getCoordinateScale();


    class Builtin implements DimensionType {
        private final boolean hasSkylight;
        private final boolean hasCeiling;
        private final float ambientLight;
        private final int minY;
        private final int height;
        private final Long fixedTime;
        private final double coordinateScale;

        public boolean hasSkylight() {
            return this.hasSkylight;
        }

        public boolean hasCeiling() {
            return this.hasCeiling;
        }

        public float getAmbientLight() {
            return this.ambientLight;
        }

        public int getMinY() {
            return this.minY;
        }

        public int getHeight() {
            return this.height;
        }

        public Long getFixedTime() {
            return this.fixedTime;
        }

        public double getCoordinateScale() {
            return this.coordinateScale;
        }

        private Builtin(final boolean hasSkylight, final boolean hasCeiling, final float ambientLight, final int minY, final int height, final Long fixedTime, final double coordinateScale) {
            this.hasSkylight = hasSkylight;
            this.hasCeiling = hasCeiling;
            this.ambientLight = ambientLight;
            this.minY = minY;
            this.height = height;
            this.fixedTime = fixedTime;
            this.coordinateScale = coordinateScale;
        }
    }
}
