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
package toomanyagents.bluemap.map.hires.block;

import toomanyagents.bluemap.util.LoadingCache;
import toomanyagents.bluemap.map.TextureGallery;
import toomanyagents.bluemap.map.hires.RenderSettings;
import toomanyagents.bluemap.map.hires.TileModelView;
import toomanyagents.bluemap.resources.pack.resourcepack.ResourcePack;
import toomanyagents.bluemap.resources.pack.resourcepack.blockstate.Variant;
import toomanyagents.bluemap.world.BlockState;
import toomanyagents.bluemap.world.block.BlockNeighborhood;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public class BlockStateModelRenderer {

    private final ResourcePack resourcePack;
    private final LoadingCache<BlockRendererType, BlockRenderer> blockRenderers;

    private final List<Variant> variants = new ArrayList<>();
    private final Consumer<Variant> addVariant = variants::add;

    public BlockStateModelRenderer(ResourcePack resourcePack, TextureGallery textureGallery, RenderSettings renderSettings) {
        this.resourcePack = resourcePack;
        this.blockRenderers = new LoadingCache<>(type -> type.create(resourcePack, textureGallery, renderSettings));
    }

    public void render(BlockNeighborhood block, TileModelView tileModel) {
        BlockState blockState = block.getBlockState();

        //shortcut for air
        if (blockState.isAir()) return;

        int modelStart = tileModel.getStart();

        // render block
        renderModel(block, blockState, tileModel.initialize());

        // add water if block is waterlogged
        if (blockState.isWaterlogged() || block.getProperties().isAlwaysWaterlogged()) {
            renderModel(block, BlockState.WATER, tileModel.initialize());
        }

        tileModel.initialize(modelStart);
    }

    private void renderModel(BlockNeighborhood block, BlockState blockState, TileModelView tileModel) {
        int modelStart = tileModel.getStart();

        var stateResource = resourcePack.getBlockState(blockState);
        if (stateResource == null) return;

        variants.clear();
        stateResource.forEach(blockState, block.getX(), block.getY(), block.getZ(), addVariant);

        //noinspection ForLoopReplaceableByForEach
        for (int i = 0; i < variants.size(); i++) {
            Variant variant = variants.get(i);
            blockRenderers.get(variant.getRenderer())
                    .render(block, variant, tileModel.initialize());
        }

        tileModel.initialize(modelStart);
    }

}
