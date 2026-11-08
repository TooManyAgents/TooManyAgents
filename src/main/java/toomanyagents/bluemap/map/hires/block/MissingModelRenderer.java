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
import toomanyagents.bluemap.logger.Logger;
import toomanyagents.bluemap.map.TextureGallery;
import toomanyagents.bluemap.map.hires.RenderSettings;
import toomanyagents.bluemap.map.hires.TileModelView;
import toomanyagents.bluemap.resources.pack.resourcepack.ResourcePack;
import toomanyagents.bluemap.resources.pack.resourcepack.blockstate.Variant;
import toomanyagents.bluemap.util.math.Color;
import toomanyagents.bluemap.world.BlockState;
import toomanyagents.bluemap.world.block.BlockNeighborhood;

public class MissingModelRenderer implements BlockRenderer {

    private static final LoadingCache<BlockState, BlockRendererType> BLOCK_RENDERER_TYPES = new LoadingCache<>(blockState -> {
        for (BlockRendererType type : BlockRendererType.REGISTRY.values())
            if (type.isFallbackFor(blockState)) return type;

        Logger.global.logDebug("No renderer found for block state: " + blockState);
        return BlockRendererType.DEFAULT;
    });

    private final LoadingCache<BlockRendererType, BlockRenderer> blockRenderers;

    public MissingModelRenderer(ResourcePack resourcePack, TextureGallery textureGallery, RenderSettings renderSettings) {
        this.blockRenderers = new LoadingCache<>(type -> type.create(resourcePack, textureGallery, renderSettings));
    }

    @Override
    public void render(BlockNeighborhood block, Variant variant, TileModelView blockModel, Color blockColor) {
        blockRenderers.get(BLOCK_RENDERER_TYPES.get(block.getBlockState()))
                .render(block, variant, blockModel, blockColor);
    }

}
