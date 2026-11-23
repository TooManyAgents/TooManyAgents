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
package toomanyagents.bluemap.resources.pack.datapack;

import toomanyagents.bluemap.logger.Logger;
import toomanyagents.bluemap.resources.ResourcePath;
import toomanyagents.bluemap.resources.adapter.ResourcesGson;
import toomanyagents.bluemap.resources.pack.Pack;
import toomanyagents.bluemap.resources.pack.PackVersion;
import toomanyagents.bluemap.resources.pack.ResourcePool;
import toomanyagents.bluemap.resources.pack.datapack.biome.DatapackBiome;
import toomanyagents.bluemap.util.Key;
import toomanyagents.bluemap.world.biome.Biome;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

public class DataPack extends Pack {

    private final ResourcePool<Biome> biomes = new ResourcePool<>();

    public DataPack(PackVersion packVersion) {
        super(packVersion);
    }

    @Override
    public void loadResources(Iterable<Path> roots) throws IOException, InterruptedException {
        Logger.global.logDebug("Loading datapack...");

        for (Path root : roots) {
            Logger.global.logDebug("Loading datapack from: " + root + " ...");
            loadResources(root);
        }

        Logger.global.logDebug("Datapack loaded.");
    }

    private void loadResources(Path root) throws InterruptedException, IOException {
        loadResourcePath(root, this::loadPath);
    }

    private void loadPath(Path root) {
        try (Stream<Path> namespaces = list(root.resolve("data"))) {
            namespaces
                    .map(path -> path.resolve("worldgen").resolve("biome"))
                    .filter(Files::isDirectory)
                    .flatMap(DataPack::walk)
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .filter(Files::isRegularFile)
                    .forEach(file -> biomes.load(
                            new ResourcePath<>(root.relativize(file), 1, 4),
                            key -> {
                                try (BufferedReader reader = Files.newBufferedReader(file)) {
                                    return new DatapackBiome(key, ResourcesGson.INSTANCE.fromJson(reader, DatapackBiome.Data.class));
                                }
                            }
                    ));
        }
    }

    public @Nullable Biome getBiome(Key biomeId) {
        return biomes.get(biomeId);
    }

}
