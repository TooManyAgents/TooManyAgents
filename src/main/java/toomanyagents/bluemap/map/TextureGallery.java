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

    private final Map<Key, TextureMapping> textureMappings;
    private int nextId;

    public TextureGallery() {
        this.textureMappings = new HashMap<>();
        this.nextId = 0;
    }

    public int get(@Nullable Key textureResourcePath) {
        if (textureResourcePath == null) textureResourcePath = ResourcePack.MISSING_TEXTURE;
        TextureMapping mapping = textureMappings.get(textureResourcePath);
        return mapping != null ? mapping.getId() : 0;
    }

    public synchronized void put(Key key, Texture texture) {
        textureMappings.compute(key, (r, mapping) -> {
            if (mapping == null)
                return new TextureMapping(nextId++, texture);
            else if (texture != null) mapping.setTexture(texture);
            return mapping;
        });
    }

    public synchronized void put(ResourcePool<Texture> texturePool) {
        this.put(ResourcePack.MISSING_TEXTURE, ResourcePack.MISSING_TEXTURE.getResource()); // put this first
        texturePool.entrySet()
                .stream()
                .sorted(Comparator
                        .comparing((Map.Entry<Key, Texture> entry) ->  {
                            Texture texture = entry.getValue();
                            return texture != null && texture.getColorPremultiplied().a < 1f;
                        })
                        .thenComparing(entry -> entry.getKey().getFormatted())
                )
                .forEach(entry -> put(entry.getKey(), entry.getValue()));
    }

    static class TextureMapping {
        private final int id;
        private @Nullable Texture texture;

        public TextureMapping(int id, @Nullable Texture texture) {
            this.id = id;
            this.texture = texture;
        }

        public int getId() {
            return id;
        }

        public @Nullable Texture getTexture() {
            return texture;
        }

        public void setTexture(@Nullable Texture texture) {
            this.texture = texture;
        }

    }

}
