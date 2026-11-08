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
package toomanyagents.bluemap.resources.pack.resourcepack.atlas;

import toomanyagents.bluemap.util.Key;
import toomanyagents.bluemap.util.Keyed;
import toomanyagents.bluemap.util.Registry;

public interface SourceType extends Keyed {
    Registry<SourceType> REGISTRY = new Registry<>(new Impl(Key.minecraft("single"), SingleSource.class), new Impl(Key.minecraft("directory"), DirectorySource.class), new Impl(Key.minecraft("filter"), Source.class), new Impl(Key.minecraft("unstitch"), UnstitchSource.class), new Impl(Key.minecraft("paletted_permutations"), PalettedPermutationsSource.class));

    Class<? extends Source> getType();


    class Impl implements SourceType {
        private final Key key;
        private final Class<? extends Source> type;

        public Impl(final Key key, final Class<? extends Source> type) {
            this.key = key;
            this.type = type;
        }

        public Key getKey() {
            return this.key;
        }

        public Class<? extends Source> getType() {
            return this.type;
        }
    }
}
