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

import com.flowpowered.math.TrigMath;
import com.flowpowered.math.vector.Vector3f;
import com.flowpowered.math.vector.Vector3i;
import com.flowpowered.math.vector.Vector4f;
import toomanyagents.bluemap.map.TextureGallery;
import toomanyagents.bluemap.map.hires.RenderSettings;
import toomanyagents.bluemap.map.hires.TileModel;
import toomanyagents.bluemap.map.hires.TileModelView;
import toomanyagents.bluemap.map.hires.block.color.BlockColorCalculator;
import toomanyagents.bluemap.resources.ResourcePath;
import toomanyagents.bluemap.resources.pack.resourcepack.ResourcePack;
import toomanyagents.bluemap.resources.pack.resourcepack.blockstate.Variant;
import toomanyagents.bluemap.resources.pack.resourcepack.model.Element;
import toomanyagents.bluemap.resources.pack.resourcepack.model.Face;
import toomanyagents.bluemap.resources.pack.resourcepack.model.Model;
import toomanyagents.bluemap.resources.pack.resourcepack.model.TextureVariable;
import toomanyagents.bluemap.resources.pack.resourcepack.texture.Texture;
import toomanyagents.bluemap.util.Direction;
import toomanyagents.bluemap.util.Key;
import toomanyagents.bluemap.util.math.Color;
import toomanyagents.bluemap.util.math.MatrixM4f;
import toomanyagents.bluemap.util.math.VectorM2f;
import toomanyagents.bluemap.util.math.VectorM3f;
import toomanyagents.bluemap.world.BlockProperties;
import toomanyagents.bluemap.world.block.BlockNeighborhood;
import toomanyagents.bluemap.world.block.ExtendedBlock;
import java.util.function.Function;

/**
 * This model builder creates a BlockStateModel using the information from parsed resource-pack json files.
 */
@SuppressWarnings("DuplicatedCode")
public class ResourceModelRenderer implements BlockRenderer {
    private static final float BLOCK_SCALE = 1.0F / 16.0F;
    private final Function<Key, Model> modelProvider;
    private final Function<Key, Texture> textureProvider;
    private final Function<String, TextureVariable> textureVariableProvider;
    private final TextureGallery textureGallery;
    private final RenderSettings renderSettings;
    private final BlockColorCalculator blockColorCalculator;
    private final VectorM3f[] corners = new VectorM3f[8];
    private final VectorM2f[] rawUvs = new VectorM2f[4];
    private final VectorM2f[] uvs = new VectorM2f[4];
    private final Color tintColor = new Color();
    private BlockNeighborhood block;
    private Variant variant;
    private Model modelResource;
    private TileModelView blockModel;

    public ResourceModelRenderer(ResourcePack resourcePack, TextureGallery textureGallery, RenderSettings renderSettings) {
        this.modelProvider = resourcePack.getModels()::get;
        this.textureProvider = resourcePack.getTextures()::get;
        this.textureVariableProvider = key -> this.modelResource.getTextures().get(key);
        this.textureGallery = textureGallery;
        this.renderSettings = renderSettings;
        this.blockColorCalculator = resourcePack.createBlockColorCalculator();
        for (int i = 0; i < corners.length; i++) corners[i] = new VectorM3f(0, 0, 0);
        for (int i = 0; i < rawUvs.length; i++) rawUvs[i] = new VectorM2f(0, 0);
    }

    @Override
    public void render(BlockNeighborhood block, Variant variant, TileModelView blockModel, Color color) {
        this.block = block;
        this.blockModel = blockModel;
        this.variant = variant;
        this.occlusionKnown = 0;
        this.modelResource = variant.getModel().getResource(modelProvider);
        if (this.modelResource == null) return;
        this.tintColor.set(0, 0, 0, -1, true);
        // render model
        int modelStart = blockModel.getStart();
        Element[] elements = modelResource.getElements();
        if (elements != null) {
            for (Element element : elements) {
                buildModelElementResource(element, blockModel.initialize());
            }
        }
        blockModel.initialize(modelStart);
        // apply model-transform
        if (variant.isTransformed()) blockModel.transform(variant.getTransformMatrix());
        //random offset
        if (block.getProperties().isRandomOffset()) {
            float dx = (hashToFloat(block.getX(), block.getZ(), 123984) - 0.5F) * 0.75F;
            float dz = (hashToFloat(block.getX(), block.getZ(), 345542) - 0.5F) * 0.75F;
            blockModel.translate(dx, 0, dz);
        }
    }

    private final MatrixM4f modelElementTransform = new MatrixM4f();

    private void buildModelElementResource(Element element, TileModelView blockModel) {
        //create faces
        Vector3f from = element.getFrom();
        Vector3f to = element.getTo();
        float minX = from.getX();
        float minY = from.getY();
        float minZ = from.getZ();
        float maxX = to.getX();
        float maxY = to.getY();
        float maxZ = to.getZ();
        VectorM3f[] c = corners;
        c[0].x = minX;
        c[0].y = minY;
        c[0].z = minZ;
        c[1].x = minX;
        c[1].y = minY;
        c[1].z = maxZ;
        c[2].x = maxX;
        c[2].y = minY;
        c[2].z = minZ;
        c[3].x = maxX;
        c[3].y = minY;
        c[3].z = maxZ;
        c[4].x = minX;
        c[4].y = maxY;
        c[4].z = minZ;
        c[5].x = minX;
        c[5].y = maxY;
        c[5].z = maxZ;
        c[6].x = maxX;
        c[6].y = maxY;
        c[6].z = minZ;
        c[7].x = maxX;
        c[7].y = maxY;
        c[7].z = maxZ;
        int modelStart = blockModel.getStart();
        createElementFace(element, Direction.DOWN, c[0], c[2], c[3], c[1]);
        createElementFace(element, Direction.UP, c[5], c[7], c[6], c[4]);
        createElementFace(element, Direction.NORTH, c[2], c[0], c[4], c[6]);
        createElementFace(element, Direction.SOUTH, c[1], c[3], c[7], c[5]);
        createElementFace(element, Direction.WEST, c[0], c[1], c[5], c[4]);
        createElementFace(element, Direction.EAST, c[3], c[2], c[6], c[7]);
        blockModel.initialize(modelStart);
        //rotate and scale down
        blockModel.transform(modelElementTransform.copy(element.getRotation().getMatrix()).scale(BLOCK_SCALE, BLOCK_SCALE, BLOCK_SCALE));
    }

    private final VectorM3f faceRotationVector = new VectorM3f(0, 0, 0);

    private void createElementFace(Element element, Direction faceDir, VectorM3f c0, VectorM3f c1, VectorM3f c2, VectorM3f c3) {
        Face face = element.getFaces().get(faceDir);
        if (face == null) return;
        Vector3i faceDirVector = faceDir.toVector();
        // The camera's pictures are fully lit, so light and caves are left out.
        // calculate faceRotationVector
        faceRotationVector.set(faceDirVector);
        faceRotationVector.rotateAndScale(element.getRotation().getMatrix());
        makeRotationRelative(faceRotationVector);
        // face culling
        if (renderSettings.isRenderTopOnly() && faceRotationVector.y < 0.01) return;
        if (face.getCullface() != null) {
            ExtendedBlock b = getRotationRelativeBlock(face.getCullface());
            BlockProperties p = b.getProperties();
            if (p.isCulling()) return;
            if (p.getCullingIdentical() && b.getBlockState().equals(block.getBlockState())) return;
        }
        // initialize the faces
        blockModel.initialize();
        blockModel.add(2);
        TileModel tileModel = blockModel.getTileModel();
        int face1 = blockModel.getStart();
        int face2 = face1 + 1;
        // ####### positions
        tileModel.setPositions(face1, c0.x, c0.y, c0.z, c1.x, c1.y, c1.z, c2.x, c2.y, c2.z);
        tileModel.setPositions(face2, c0.x, c0.y, c0.z, c2.x, c2.y, c2.z, c3.x, c3.y, c3.z);
        // ####### texture
        ResourcePath<Texture> texturePath = face.getTexture().getTexturePath(textureVariableProvider);
        int textureId = textureGallery.get(texturePath);
        tileModel.setMaterialIndex(face1, textureId);
        tileModel.setMaterialIndex(face2, textureId);
        // ####### UV
        Vector4f uvRaw = face.getUv();
        float uvx = uvRaw.getX() / 16.0F;
        float uvy = uvRaw.getY() / 16.0F;
        float uvz = uvRaw.getZ() / 16.0F;
        float uvw = uvRaw.getW() / 16.0F;
        rawUvs[0].set(uvx, uvw);
        rawUvs[1].set(uvz, uvw);
        rawUvs[2].set(uvz, uvy);
        rawUvs[3].set(uvx, uvy);
        // face-rotation
        int rotationSteps = Math.floorDiv(face.getRotation(), 90) % 4;
        if (rotationSteps < 0) rotationSteps += 4;
        for (int i = 0; i < 4; i++) uvs[i] = rawUvs[(rotationSteps + i) % 4];
        // UV-Lock counter-rotation
        if (variant.isUvlock() && variant.isTransformed()) {
            float uvRotation = uvLockRotation(faceDir);
            float cx = TrigMath.cos(uvRotation);
            float cy = TrigMath.sin(uvRotation);
            for (VectorM2f uv : uvs) {
                uv.translate(-0.5F, -0.5F);
                uv.rotate(cx, cy);
                uv.translate(0.5F, 0.5F);
            }
        }
        tileModel.setUvs(face1, uvs[0].x, uvs[0].y, uvs[1].x, uvs[1].y, uvs[2].x, uvs[2].y);
        tileModel.setUvs(face2, uvs[0].x, uvs[0].y, uvs[2].x, uvs[2].y, uvs[3].x, uvs[3].y);
        // ####### face-tint
        if (face.getTintindex() >= 0) {
            if (tintColor.a < 0) {
                blockColorCalculator.getBlockColor(block, tintColor);
            }
            tileModel.setColor(face1, tintColor.r, tintColor.g, tintColor.b);
            tileModel.setColor(face2, tintColor.r, tintColor.g, tintColor.b);
        } else {
            tileModel.setColor(face1, 1.0F, 1.0F, 1.0F);
            tileModel.setColor(face2, 1.0F, 1.0F, 1.0F);
        }
        // ######## AO
        float ao0 = 1.0F;
        float ao1 = 1.0F;
        float ao2 = 1.0F;
        float ao3 = 1.0F;
        if (modelResource.isAmbientocclusion()) {
            ao0 = testAo(c0, faceDir);
            ao1 = testAo(c1, faceDir);
            ao2 = testAo(c2, faceDir);
            ao3 = testAo(c3, faceDir);
        }
        tileModel.setAOs(face1, ao0, ao1, ao2);
        tileModel.setAOs(face2, ao0, ao2, ao3);
    }

    private final VectorM3f rotatedNormal = new VectorM3f(0, 0, 0);
    private final VectorM3f rotatedUp = new VectorM3f(0, 0, 0);
    private final VectorM3f projectedWorldUp = new VectorM3f(0, 0, 0);

    private float uvLockRotation(Direction direction) {
        if (!variant.isTransformed()) return 0.0F;
        makeRotationRelative(rotatedNormal.set(direction.toVector()));
        makeRotationRelative(rotatedUp.set(direction.getLocalUp().toVector()));
        // project world-up (0, 1, 0) onto rotated face
        projectedWorldUp.set(0.0F, 1.0F, 0.0F);
        float dot = projectedWorldUp.dot(rotatedNormal);
        projectedWorldUp.set(rotatedNormal);
        projectedWorldUp.mul(dot);
        projectedWorldUp.set(0.0F - projectedWorldUp.x, 1.0F - projectedWorldUp.y, 0.0F - projectedWorldUp.z);
        // special case, if we are close to up or down, the rotation should be locked to NORTH/SOUTH (localUp)
        if (projectedWorldUp.lengthSquared() < 0.01) {
            Direction upDown = rotatedNormal.y > 0.0F ? Direction.UP : Direction.DOWN;
            projectedWorldUp.set(upDown.getLocalUp().toVector());
        } else {
            projectedWorldUp.normalize();
        }
        // compute angle between rotatedUp and projectedWorldUp around rotatedNormal
        dot = rotatedUp.dot(projectedWorldUp);
        return (float) TrigMath.atan2(rotatedUp.cross(projectedWorldUp).dot(rotatedNormal), dot);
    }

    private ExtendedBlock getRotationRelativeBlock(Direction direction) {
        return getRotationRelativeBlock(direction.toVector());
    }

    private ExtendedBlock getRotationRelativeBlock(Vector3i direction) {
        return getRotationRelativeBlock(direction.getX(), direction.getY(), direction.getZ());
    }

    private final VectorM3f rotationRelativeBlockDirection = new VectorM3f(0, 0, 0);

    private ExtendedBlock getRotationRelativeBlock(int dx, int dy, int dz) {
        rotationRelativeBlockDirection.set(dx, dy, dz);
        makeRotationRelative(rotationRelativeBlockDirection);
        return block.getNeighborBlock(Math.round(rotationRelativeBlockDirection.x), Math.round(rotationRelativeBlockDirection.y), Math.round(rotationRelativeBlockDirection.z));
    }

    private void makeRotationRelative(VectorM3f direction) {
        if (variant.isTransformed()) direction.rotateAndScale(variant.getTransformMatrix());
    }

    private float testAo(VectorM3f vertex, Direction dir) {
        Vector3i dirVec = dir.toVector();
        int occluding = 0;
        int x = 0;
        if (vertex.x == 16) {
            x = 1;
        } else if (vertex.x == 0) {
            x = -1;
        }
        int y = 0;
        if (vertex.y == 16) {
            y = 1;
        } else if (vertex.y == 0) {
            y = -1;
        }
        int z = 0;
        if (vertex.z == 16) {
            z = 1;
        } else if (vertex.z == 0) {
            z = -1;
        }
        if (x * dirVec.getX() + y * dirVec.getY() > 0 && isOccluding(x, y, 0)) occluding++;
        if (x * dirVec.getX() + z * dirVec.getZ() > 0 && isOccluding(x, 0, z)) occluding++;
        if (y * dirVec.getY() + z * dirVec.getZ() > 0 && isOccluding(0, y, z)) occluding++;
        if (x * dirVec.getX() + y * dirVec.getY() + z * dirVec.getZ() > 0 && isOccluding(x, y, z)) occluding++;
        if (occluding > 3) occluding = 3;
        return Math.max(0.0F, Math.min(1.0F - occluding * 0.25F, 1.0F));
    }

    // Which of this block's 27 neighbors occlude, by their offset before rotation: each looked up once per variant.
    private int occlusionKnown, occlusion;

    private boolean isOccluding(int dx, int dy, int dz) {
        int bit = 1 << ((dx + 1) * 9 + (dy + 1) * 3 + dz + 1);
        if ((occlusionKnown & bit) == 0) {
            occlusionKnown |= bit;
            if (getRotationRelativeBlock(dx, dy, dz).getProperties().isOccluding()) occlusion |= bit;
            else occlusion &= ~bit;
        }
        return (occlusion & bit) != 0;
    }

    private static float hashToFloat(int x, int z, long seed) {
        final long hash = x * 73428767L ^ z * 4382893L ^ seed * 457;
        return (hash * (hash + 456149) & 16777215) / (float) 16777216;
    }

    public Function<Key, Model> getModelProvider() {
        return this.modelProvider;
    }

    public Function<Key, Texture> getTextureProvider() {
        return this.textureProvider;
    }

    public Function<String, TextureVariable> getTextureVariableProvider() {
        return this.textureVariableProvider;
    }

    public TextureGallery getTextureGallery() {
        return this.textureGallery;
    }

    public RenderSettings getRenderSettings() {
        return this.renderSettings;
    }

    public BlockColorCalculator getBlockColorCalculator() {
        return this.blockColorCalculator;
    }
}
