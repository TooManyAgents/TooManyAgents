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
package toomanyagents.bluemap.map;

import toomanyagents.bluemap.resources.pack.ResourcePool;
import toomanyagents.bluemap.resources.pack.resourcepack.ResourcePack;
import toomanyagents.bluemap.resources.pack.resourcepack.texture.Texture;
import toomanyagents.bluemap.util.Key;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

public class TextureGallery {

    private final Map<Key, Integer> textureIds = new HashMap<>();
    private int nextId;

    public int get(@Nullable Key textureResourcePath) {
        if (textureResourcePath == null) textureResourcePath = ResourcePack.MISSING_TEXTURE;
        Integer id = textureIds.get(textureResourcePath);
        return id != null ? id : 0;
    }

    private void put(Key key) {
        textureIds.computeIfAbsent(key, k -> nextId++);
    }

    public synchronized void put(ResourcePool<Texture> texturePool) {
        this.put(ResourcePack.MISSING_TEXTURE); // put this first
        texturePool.entrySet()
                .stream()
                .sorted(Comparator
                        .comparing((Map.Entry<Key, Texture> entry) ->  {
                            Texture texture = entry.getValue();
                            return texture != null && texture.isTransparent();
                        })
                        .thenComparing(entry -> entry.getKey().getFormatted())
                )
                .forEach(entry -> put(entry.getKey()));
    }

}
