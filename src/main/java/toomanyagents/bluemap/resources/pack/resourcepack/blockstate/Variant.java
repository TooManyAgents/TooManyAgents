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
package toomanyagents.bluemap.resources.pack.resourcepack.blockstate;

import toomanyagents.bluemap.map.hires.block.BlockRendererType;
import toomanyagents.bluemap.resources.ResourcePath;
import toomanyagents.bluemap.resources.adapter.PostDeserialize;
import toomanyagents.bluemap.resources.pack.resourcepack.ResourcePack;
import toomanyagents.bluemap.resources.pack.resourcepack.model.Model;
import toomanyagents.bluemap.util.math.MatrixM4f;

@SuppressWarnings({"FieldMayBeFinal", "FieldCanBeLocal", "unused"})
public class Variant {
    private BlockRendererType renderer = BlockRendererType.DEFAULT;
    private ResourcePath<Model> model = ResourcePack.MISSING_BLOCK_MODEL;
    private float x = 0;
    private float y = 0;
    private float z = 0;
    private boolean uvlock = false;
    private double weight = 1;
    private transient boolean transformed;
    private transient MatrixM4f transformMatrix;

    public Variant(ResourcePath<Model> model) {
        this.model = model;
        init();
    }

    public Variant(ResourcePath<Model> model, float x, float y, float z) {
        this.model = model;
        this.x = x;
        this.y = y;
        this.z = z;
        init();
    }

    public Variant(ResourcePath<Model> model, float x, float y, float z, boolean uvlock, double weight) {
        this.model = model;
        this.x = x;
        this.y = y;
        this.z = z;
        this.uvlock = uvlock;
        this.weight = weight;
        init();
    }

    @PostDeserialize
    private void init() {
        this.transformed = x != 0 || y != 0 || z != 0;
        this.transformMatrix = new MatrixM4f().translate(-0.5F, -0.5F, -0.5F).rotateYXZ(-x, -y, -z).translate(0.5F, 0.5F, 0.5F);
    }

    public BlockRendererType getRenderer() {
        return this.renderer;
    }

    public ResourcePath<Model> getModel() {
        return this.model;
    }

    public float getX() {
        return this.x;
    }

    public float getY() {
        return this.y;
    }

    public float getZ() {
        return this.z;
    }

    public boolean isUvlock() {
        return this.uvlock;
    }

    public double getWeight() {
        return this.weight;
    }

    public boolean isTransformed() {
        return this.transformed;
    }

    public MatrixM4f getTransformMatrix() {
        return this.transformMatrix;
    }

    private Variant() {
    }

    public void setRenderer(final BlockRendererType renderer) {
        this.renderer = renderer;
    }
}
