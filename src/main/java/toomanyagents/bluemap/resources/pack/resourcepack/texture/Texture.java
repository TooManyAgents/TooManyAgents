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
package toomanyagents.bluemap.resources.pack.resourcepack.texture;

import toomanyagents.bluemap.util.BufferedImageUtil;

import java.awt.image.BufferedImage;

public class Texture {

    private final BufferedImage image;
    private final boolean transparent, halfTransparent;

    private Texture(BufferedImage image) {
        this.image = image;
        this.transparent = BufferedImageUtil.transparent(image);
        this.halfTransparent = BufferedImageUtil.halfTransparent(image);
    }

    public static Texture from(BufferedImage image) {
        return new Texture(image);
    }

    public BufferedImage getTextureImage() {
        return image;
    }

    /** Whether any pixel lets what's behind show through, so faces behind it can't be culled. */
    public boolean isTransparent() {
        return transparent;
    }

    public boolean isHalfTransparent() {
        return halfTransparent;
    }

}
