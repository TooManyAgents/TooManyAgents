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
package toomanyagents.bluemap.resources.pack.datapack.dimension;

import toomanyagents.bluemap.world.DimensionType;

public class DimensionTypeData implements DimensionType {
    private boolean natural;
    private boolean hasSkylight;
    private boolean hasCeiling;
    private float ambientLight;
    private int minY;
    private int height;
    private Long fixedTime;
    private double coordinateScale;

    public DimensionTypeData() {
    }

    public boolean isNatural() {
        return this.natural;
    }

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

    public void setNatural(final boolean natural) {
        this.natural = natural;
    }

    /**
     * @return {@code this}.
     */
    public DimensionTypeData hasSkylight(final boolean hasSkylight) {
        this.hasSkylight = hasSkylight;
        return this;
    }

    /**
     * @return {@code this}.
     */
    public DimensionTypeData hasCeiling(final boolean hasCeiling) {
        this.hasCeiling = hasCeiling;
        return this;
    }

    public void setAmbientLight(final float ambientLight) {
        this.ambientLight = ambientLight;
    }

    public void setMinY(final int minY) {
        this.minY = minY;
    }

    public void setHeight(final int height) {
        this.height = height;
    }

    public void setFixedTime(final Long fixedTime) {
        this.fixedTime = fixedTime;
    }

    public void setCoordinateScale(final double coordinateScale) {
        this.coordinateScale = coordinateScale;
    }

    @java.lang.Override
    public boolean equals(final java.lang.Object o) {
        if (o == this) return true;
        if (!(o instanceof DimensionTypeData)) return false;
        final DimensionTypeData other = (DimensionTypeData) o;
        if (!other.canEqual((java.lang.Object) this)) return false;
        if (this.isNatural() != other.isNatural()) return false;
        if (this.hasSkylight() != other.hasSkylight()) return false;
        if (this.hasCeiling() != other.hasCeiling()) return false;
        if (java.lang.Float.compare(this.getAmbientLight(), other.getAmbientLight()) != 0) return false;
        if (this.getMinY() != other.getMinY()) return false;
        if (this.getHeight() != other.getHeight()) return false;
        if (java.lang.Double.compare(this.getCoordinateScale(), other.getCoordinateScale()) != 0) return false;
        final java.lang.Object this$fixedTime = this.getFixedTime();
        final java.lang.Object other$fixedTime = other.getFixedTime();
        if (this$fixedTime == null ? other$fixedTime != null : !this$fixedTime.equals(other$fixedTime)) return false;
        return true;
    }

    protected boolean canEqual(final java.lang.Object other) {
        return other instanceof DimensionTypeData;
    }

    @java.lang.Override
    public int hashCode() {
        final int PRIME = 59;
        int result = 1;
        result = result * PRIME + (this.isNatural() ? 79 : 97);
        result = result * PRIME + (this.hasSkylight() ? 79 : 97);
        result = result * PRIME + (this.hasCeiling() ? 79 : 97);
        result = result * PRIME + java.lang.Float.floatToIntBits(this.getAmbientLight());
        result = result * PRIME + this.getMinY();
        result = result * PRIME + this.getHeight();
        final long $coordinateScale = java.lang.Double.doubleToLongBits(this.getCoordinateScale());
        result = result * PRIME + (int) ($coordinateScale >>> 32 ^ $coordinateScale);
        final java.lang.Object $fixedTime = this.getFixedTime();
        result = result * PRIME + ($fixedTime == null ? 43 : $fixedTime.hashCode());
        return result;
    }

    @java.lang.Override
    public java.lang.String toString() {
        return "DimensionTypeData(natural=" + this.isNatural() + ", hasSkylight=" + this.hasSkylight() + ", hasCeiling=" + this.hasCeiling() + ", ambientLight=" + this.getAmbientLight() + ", minY=" + this.getMinY() + ", height=" + this.getHeight() + ", fixedTime=" + this.getFixedTime() + ", coordinateScale=" + this.getCoordinateScale() + ")";
    }
}
