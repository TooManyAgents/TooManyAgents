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
package toomanyagents.bluemap.resources.pack;

import com.google.gson.Gson;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import toomanyagents.bluemap.resources.adapter.AbstractTypeAdapterFactory;
import org.jetbrains.annotations.Nullable;
import java.io.IOException;

@SuppressWarnings({"FieldMayBeFinal", "unused"})
public class PackMeta {
    private Overlays overlays = new Overlays();


    public static class Overlays {
        private Overlay[] entries = new Overlay[0];

        public Overlay[] getEntries() {
            return this.entries;
        }
    }


    public static class Overlay {
        @JsonAdapter(PackVersion.MinAdapter.class)
        private PackVersion minFormat;
        @JsonAdapter(PackVersion.MaxAdapter.class)
        private PackVersion maxFormat;
        @Nullable
        private String directory;
        // <= 1.21.8
        private VersionRange formats = new VersionRange();

        public boolean includes(PackVersion version) {
            // <= 1.21.8
            if (minFormat == null || maxFormat == null) {
                return formats.includes(version.getMajor());
            }
            return version.isGreaterOrEqual(minFormat) && version.isSmallerOrEqual(maxFormat);
        }

        @Nullable
        public String getDirectory() {
            return this.directory;
        }
    }


    @JsonAdapter(VersionRange.Adapter.class)
    public static class VersionRange {
        private int minInclusive = Integer.MIN_VALUE;
        private int maxInclusive = Integer.MAX_VALUE;

        public boolean includes(int version) {
            return version >= minInclusive && version <= maxInclusive;
        }


        private static class Adapter extends AbstractTypeAdapterFactory<VersionRange> {
            public Adapter() {
                super(VersionRange.class);
            }

            @Override
            public VersionRange read(JsonReader in, Gson gson) throws IOException {
                return switch (in.peek()) {
                    case NUMBER -> {
                        int version = in.nextInt();
                        yield new VersionRange(version, version);
                    }
                    case BEGIN_ARRAY -> {
                        in.beginArray();
                        VersionRange range = new VersionRange(in.nextInt(), in.nextInt());
                        while (in.peek() != JsonToken.END_ARRAY) in.skipValue();
                        in.endArray();
                        yield range;
                    }
                    default -> gson.getDelegateAdapter(this, TypeToken.get(VersionRange.class)).read(in);
                };
            }
        }

        public VersionRange() {
        }

        public VersionRange(final int minInclusive, final int maxInclusive) {
            this.minInclusive = minInclusive;
            this.maxInclusive = maxInclusive;
        }
    }

    public Overlays getOverlays() {
        return this.overlays;
    }
}
