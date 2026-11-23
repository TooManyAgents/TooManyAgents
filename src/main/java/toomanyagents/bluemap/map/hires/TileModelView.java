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
package toomanyagents.bluemap.map.hires;

import toomanyagents.bluemap.util.math.MatrixM4f;

public class TileModelView {

    private TileModel tileModel;
    private int start, size;

    public TileModelView(TileModel tileModel) {
        initialize(tileModel);
    }

    public TileModelView initialize(TileModel hiresTile) {
        this.tileModel = hiresTile;
        this.start = hiresTile.size();
        this.size = 0;

        return this;
    }

    public TileModelView initialize(int start) {
        this.start = start;
        this.size = tileModel.size() - start;

        return this;
    }

    public TileModelView initialize() {
        this.start = tileModel.size();
        this.size = 0;

        return this;
    }

    public int add(int count) {
        int s = tileModel.add(count);
        if (s != start + size) throw new IllegalStateException("Size of HiresTileModel had external changes since view-initialisation!");
        this.size += count;
        return s;
    }

    public TileModelView scale(float sx, float sy, float sz) {
        tileModel.scale(start, size, sx, sy, sz);
        return this;
    }

    public TileModelView translate(float dx, float dy, float dz) {
        tileModel.translate(start, size, dx, dy, dz);
        return this;
    }

    public TileModelView transform(MatrixM4f t) {
        tileModel.transform(start, size, t);
        return this;
    }

    public TileModel getTileModel() {
        return tileModel;
    }

    public int getStart() {
        return start;
    }

}
