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
package toomanyagents.bluemap.resources.pack.resourcepack;

import java.util.concurrent.ForkJoinPool;
import toomanyagents.bluemap.util.LoadingCache;
import toomanyagents.bluemap.logger.Logger;
import toomanyagents.bluemap.map.hires.block.color.BlockColorCalculator;
import toomanyagents.bluemap.resources.BlockColorsConfig;
import toomanyagents.bluemap.resources.BlockPropertiesConfig;
import toomanyagents.bluemap.resources.ResourcePath;
import toomanyagents.bluemap.resources.adapter.ResourcesGson;
import toomanyagents.bluemap.resources.pack.Pack;
import toomanyagents.bluemap.resources.pack.PackVersion;
import toomanyagents.bluemap.resources.pack.ResourcePool;
import toomanyagents.bluemap.resources.pack.resourcepack.atlas.Atlas;
import toomanyagents.bluemap.resources.pack.resourcepack.blockstate.BlockState;
import toomanyagents.bluemap.resources.pack.resourcepack.model.Model;
import toomanyagents.bluemap.resources.pack.resourcepack.model.TextureVariable;
import toomanyagents.bluemap.resources.pack.resourcepack.texture.ColorMap;
import toomanyagents.bluemap.resources.pack.resourcepack.texture.Texture;
import toomanyagents.bluemap.util.*;
import toomanyagents.bluemap.world.BlockProperties;
import javax.imageio.ImageIO;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.stream.Stream;

public class ResourcePack extends Pack {

    public interface Extension<T extends ResourcePackExtension> extends Keyed {
        Registry<Extension<?>> REGISTRY = new Registry<>();

        T create(ResourcePack pack);
    }

    public static final ResourcePath<BlockState> MISSING_BLOCK_STATE = new ResourcePath<>("bluemap", "missing");
    public static final ResourcePath<Model> MISSING_BLOCK_MODEL = new ResourcePath<>("bluemap", "block/missing");
    public static final ResourcePath<Texture> MISSING_TEXTURE = new ResourcePath<>("bluemap", "block/missing");
    private static final Key BLOCKS_ATLAS = Key.minecraft("blocks");
    private final ResourcePool<Atlas> atlases;
    private final ResourcePool<BlockState> blockStates;
    private final ResourcePool<Model> models;
    private final ResourcePool<Texture> textures;
    private final ResourcePool<ColorMap> colormaps;
    private final BlockColorsConfig blockColorsConfig;
    private final BlockPropertiesConfig blockPropertiesConfig;
    private final LoadingCache<toomanyagents.bluemap.world.BlockState, BlockState> blockStateCache;
    private final LoadingCache<toomanyagents.bluemap.world.BlockState, BlockProperties> blockPropertiesCache;
    private final Map<Extension<?>, ResourcePackExtension> extensions;

    public ResourcePack(PackVersion packVersion) {
        super(packVersion);
        this.atlases = new ResourcePool<>();
        this.blockStates = new ResourcePool<>();
        this.models = new ResourcePool<>();
        this.textures = new ResourcePool<>();
        this.colormaps = new ResourcePool<>();
        this.blockColorsConfig = new BlockColorsConfig();
        this.blockPropertiesConfig = new BlockPropertiesConfig();
        this.blockStateCache = new LoadingCache<>(this::loadBlockState);
        this.blockPropertiesCache = new LoadingCache<>(this::loadBlockProperties);
        this.extensions = new HashMap<>();
        for (Extension<?> extensionType : Extension.REGISTRY.values()) extensions.put(extensionType, extensionType.create(this));
    }

    @Override
    public synchronized void loadResources(Iterable<Path> roots) throws IOException, InterruptedException {
        Logger.global.logInfo("Loading resources...");
        // resources
        for (Path root : roots) {
            if (Thread.interrupted()) throw new InterruptedException();
            Logger.global.logDebug("Loading resources from: " + root + " ...");
            loadResourcePath(root, this::loadResources);
        }
        // extensions
        for (var extension : extensions.entrySet()) {
            if (Thread.interrupted()) throw new InterruptedException();
            Logger.global.logDebug("Loading extension: " + extension.getKey().getKey());
            extension.getValue().loadResources(roots);
        }
        // texture filter
        Logger.global.logDebug("Collecting texture-keys...");
        Set<Key> usedTextureKeys = collectUsedTextureKeys();
        Logger.global.logDebug("Found " + usedTextureKeys.size() + " texture-keys.");
        // textures
        for (Path root : roots) {
            if (Thread.interrupted()) throw new InterruptedException();
            Logger.global.logDebug("Loading textures from: " + root + " ...");
            loadResourcePath(root, path -> getBlocksAtlas().load(path, textures, usedTextureKeys::contains));
        }
        // bake
        if (Thread.interrupted()) throw new InterruptedException();
        Logger.global.logDebug("Baking resources...");
        bake(usedTextureKeys::contains);
        // bake extensions
        for (var extension : extensions.entrySet()) {
            if (Thread.interrupted()) throw new InterruptedException();
            Logger.global.logDebug("Baking extension: " + extension.getKey().getKey());
            extension.getValue().bake();
        }
        Logger.global.logInfo("Resources loaded.");
    }

    private void loadResources(Path root) throws IOException {
        try {
            // Atlases, blockstates, models, colormaps and block color and property configs, in parallel.
            CompletableFuture.allOf(CompletableFuture.runAsync(() -> {
                try (Stream<Path> namespaces = list(root.resolve("assets"))) {
                    namespaces.map(path -> path.resolve("atlases")).filter(Files::isDirectory).flatMap(Pack::walk).filter(path -> path.getFileName().toString().endsWith(".json")).filter(Files::isRegularFile).forEach(file -> atlases.load(new ResourcePath<>(root.relativize(file), 1, 3), key -> {
                        try (BufferedReader reader = Files.newBufferedReader(file)) {
                            return ResourcesGson.INSTANCE.fromJson(reader, Atlas.class);
                        }
                    }, Atlas::add));
                }
            }, ForkJoinPool.commonPool()), CompletableFuture.runAsync(() -> {
                try (Stream<Path> namespaces = list(root.resolve("assets"))) {
                    namespaces.map(path -> path.resolve("blockstates")).filter(Files::isDirectory).flatMap(ResourcePack::walk).filter(path -> path.getFileName().toString().endsWith(".json")).filter(Files::isRegularFile).forEach(file -> blockStates.load(new ResourcePath<>(root.relativize(file), 1, 3), key -> {
                        try (BufferedReader reader = Files.newBufferedReader(file)) {
                            return ResourcesGson.INSTANCE.fromJson(reader, BlockState.class);
                        }
                    }));
                }
            }, ForkJoinPool.commonPool()), CompletableFuture.runAsync(() -> {
                try (Stream<Path> namespaces = list(root.resolve("assets"))) {
                    namespaces.map(path -> path.resolve("models")).filter(Files::isDirectory).flatMap(ResourcePack::walk).filter(path -> path.getFileName().toString().endsWith(".json")).filter(Files::isRegularFile).forEach(file -> models.load(new ResourcePath<>(root.relativize(file), 1, 3), key -> {
                        try (BufferedReader reader = Files.newBufferedReader(file)) {
                            return ResourcesGson.INSTANCE.fromJson(reader, Model.class);
                        }
                    }));
                }
            }, ForkJoinPool.commonPool()), CompletableFuture.runAsync(() -> {
                try (Stream<Path> namespaces = list(root.resolve("assets"))) {
                    namespaces.map(path -> path.resolve("textures").resolve("colormap")).filter(Files::isDirectory).flatMap(ResourcePack::walk).filter(path -> path.getFileName().toString().endsWith(".png")).filter(Files::isRegularFile).forEach(file -> colormaps.load(new ResourcePath<>(root.relativize(file), 1, 3), key -> {
                        try (InputStream in = Files.newInputStream(file)) {
                            return new ColorMap(ImageIO.read(in));
                        }
                    }));
                }
            }, ForkJoinPool.commonPool()), CompletableFuture.runAsync(() -> {
                try (Stream<Path> namespaces = list(root.resolve("assets"))) {
                    namespaces.map(path -> path.resolve("blockColors.json")).filter(Files::isRegularFile).forEach(file -> {
                        try {
                            blockColorsConfig.load(file);
                        } catch (Exception ex) {
                            Logger.global.logDebug("Failed to parse resource-file \'" + file + "\': " + ex);
                        }
                    });
                }
            }, ForkJoinPool.commonPool()), CompletableFuture.runAsync(() -> {
                try (Stream<Path> namespaces = list(root.resolve("assets"))) {
                    namespaces.map(path -> path.resolve("blockProperties.json")).filter(Files::isRegularFile).forEach(file -> {
                        try {
                            blockPropertiesConfig.load(file);
                        } catch (Exception ex) {
                            Logger.global.logDebug("Failed to parse resource-file \'" + file + "\': " + ex);
                        }
                    });
                }
            }, ForkJoinPool.commonPool())).join();
        } catch (RuntimeException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof IOException ioEx) throw ioEx;
            if (cause != null) throw new IOException(cause);
            throw new IOException(ex);
        }
    }

    private void bake(Predicate<Key> textureFilter) throws IOException, InterruptedException {
        // bake textures
        getBlocksAtlas().bake(textures, textureFilter);
        if (Thread.interrupted()) throw new InterruptedException();
        // optimize references
        for (Model model : models.values()) {
            model.optimize(textures);
        }
        if (Thread.interrupted()) throw new InterruptedException();
        // apply model parents
        for (Model model : models.values()) {
            model.applyParent(models);
        }
        if (Thread.interrupted()) throw new InterruptedException();
        // calculate model properties
        for (Model model : models.values()) {
            model.calculateProperties(textures);
        }
    }

    private Set<Key> collectUsedTextureKeys() {
        Set<Key> usedTextures = new HashSet<>();
        usedTextures.add(MISSING_TEXTURE);
        for (Model model : models.values()) {
            model.allTextures().filter(textureVariable -> !textureVariable.isReference()).forEach(textureVariable -> usedTextures.add(textureVariable.getTexturePath()));
        }
        for (ResourcePackExtension extension : extensions.values()) {
            usedTextures.addAll(extension.collectUsedTextureKeys());
        }
        return usedTextures;
    }

    private Atlas getBlocksAtlas() {
        Atlas blocksAtlas = atlases.get(BLOCKS_ATLAS);
        if (blocksAtlas != null) return blocksAtlas;
        Logger.global.noFloodWarning("blocks-atlas-missing", "Atlas " + BLOCKS_ATLAS + " is missing or got accessed before loaded!");
        return new Atlas();
    }

    public BlockState getBlockState(toomanyagents.bluemap.world.BlockState blockState) {
        return blockStateCache.get(blockState);
    }

    private BlockState loadBlockState(toomanyagents.bluemap.world.BlockState blockState) {
        Key key = blockState.getId();
        for (ResourcePackExtension extension : extensions.values()) {
            key = extension.getBlockStateKey(key);
        }
        return blockStates.get(key);
    }

    public BlockProperties getBlockProperties(toomanyagents.bluemap.world.BlockState state) {
        return blockPropertiesCache.get(state);
    }

    private BlockProperties loadBlockProperties(toomanyagents.bluemap.world.BlockState state) {
        BlockProperties.Builder props = BlockProperties.builder();
        // collect properties from extensions
        for (ResourcePackExtension extension : extensions.values()) {
            extension.getBlockProperties(state, props);
        }
        // explicitly configured properties always have priority -> overwrite
        props.from(blockPropertiesConfig.getBlockProperties(state));
        // calculate culling and occlusion from model if UNDEFINED
        if (props.isOccluding() == Tristate.UNDEFINED || props.isCulling() == Tristate.UNDEFINED) {
            BlockState resource = getBlockState(state);
            if (resource != null) {
                resource.forEach(state, 0, 0, 0, variant -> {
                    Model model = variant.getModel().getResource(models::get);
                    if (model != null) {
                        if (props.isOccluding() == Tristate.UNDEFINED) props.occluding(model.isOccluding());
                        if (props.isCulling() == Tristate.UNDEFINED) props.culling(model.isCulling());
                    }
                });
            }
        }
        return props.build();
    }

    public BlockColorCalculator createBlockColorCalculator() {
        return blockColorsConfig.createBlockColorCalculator(this);
    }

    @SuppressWarnings({"unchecked", "unused"})
    public <T extends ResourcePackExtension> T getExtension(Extension<T> extensionType) {
        return (T) extensions.get(extensionType);
    }

    public ResourcePool<Atlas> getAtlases() {
        return this.atlases;
    }

    public ResourcePool<BlockState> getBlockStates() {
        return this.blockStates;
    }

    public ResourcePool<Model> getModels() {
        return this.models;
    }

    public ResourcePool<Texture> getTextures() {
        return this.textures;
    }

    public ResourcePool<ColorMap> getColormaps() {
        return this.colormaps;
    }
}
