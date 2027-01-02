package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import toomanyagents.ui.Picture.Face;
//? if >=26.3 {
import com.mojang.blaze3d.vertex.QuadInstance;
import java.util.Comparator;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.feature.phase.TranslucentFeatureRenderPhase;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemDisplayContext;
import net.neoforged.neoforge.client.ClientHooks;
//?} else {
/*import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.entity.EntityRenderer;
import org.lwjgl.opengl.GL11;
*///?}

/**
 * What a mob looks like, as the faces its own renderer draws, written down instead of drawn. This works for any mod's
 * mob. Nothing says which faces are its head, so it is drawn twice, the second time looking to the side: its head is what turned.
 */
record MobShape(List<Part> parts, boolean hasHead) {
    /** seen: the corners of what shows of a face, as textures are clear around a shape like an ear. turns: whether it turns with the head. */
    private record Part(Face face, Vector3f[] seen, float area, Vector3f middle, boolean turns) {}

    // How much of the picture a head's bulk takes.
    private static final float HEAD = 0.84F;

    /** A plain block, for a mob nothing else can stand for. */
    static final MobShape BLANK = new MobShape(List.of(
        side(new Vector3f(0, 1, 0), new Vector3f(1, 1, 0), new Vector3f(1, 1, 1), new Vector3f(0, 1, 1)),
        side(new Vector3f(1, 1, 1), new Vector3f(1, 1, 0), new Vector3f(1, 0, 0), new Vector3f(1, 0, 1)),
        side(new Vector3f(1, 1, 0), new Vector3f(0, 1, 0), new Vector3f(0, 0, 0), new Vector3f(1, 0, 0))), true);

    private static Part side(Vector3f... at) { return new Part(new Face(at, new float[4], new float[4], 0xFF9C9E92, null, false, false), at, 1, at[0], true); }

    static MobShape of(LivingEntity mob) {
        List<Raw> ahead = draw(mob, 0), aside = draw(mob, 30);
        var turned = new float[ahead.size()];
        float most = 0;
        if (aside.size() == ahead.size()) for (int i = 0; i < turned.length; i++) most = Math.max(most, turned[i] = turn(ahead.get(i).at, aside.get(i).at));
        var textures = new HashMap<Identifier, Optional<Pixels>>();
        var atlases = new HashMap<Identifier, Optional<TextureAtlas>>();
        var parts = new ArrayList<Part>();
        for (int i = 0; i < turned.length; i++) {
            var part = part(ahead.get(i), most > 0.05F && turned[i] > most * 0.6F, textures, atlases);
            if (part != null) parts.add(part);
        }
        // Ears or horns that turn by themselves aren't a head.
        float head = largest(parts.stream().filter(Part::turns).toList()), body = largest(parts.stream().filter(part -> !part.turns).toList());
        return new MobShape(parts, head > 0 && head > body * 0.06F);
    }

    /** It or its head in the middle of a square this many pixels wide. */
    Picture picture(boolean head, int pixels) {
        var shown = shown(head);
        float[] all = bounds(shown, 0);
        float size = pixels / Math.max(all[2] - all[0], all[3] - all[1]), x = (all[0] + all[2]) / 2, y = (all[1] + all[3]) / 2;
        if (head) {
            float[] bulk = bounds(shown, largest(shown) * 0.45F);
            size = Math.min(size, pixels * HEAD / Math.max(bulk[2] - bulk[0], bulk[3] - bulk[1]));
            x = middle(all[0], all[2], (bulk[0] + bulk[2]) / 2, pixels / size);
            y = middle(all[1], all[3], (bulk[1] + bulk[3]) / 2, pixels / size);
        }
        return Picture.of(shown.stream().map(Part::face).toList(), pixels, size, x, y);
    }

    private List<Part> shown(boolean head) { return head ? parts.stream().filter(Part::turns).toList() : parts; }

    /** Centered on its bulk, moved only as far as keeps all of it in the room. */
    private static float middle(float low, float high, float bulk, float room) {
        return high - low >= room ? (low + high) / 2 : Math.clamp(bulk, high - room / 2, low + room / 2);
    }

    /** Where the parts at least this large are in the view: left, bottom, right, top. Thin ones, such as antlers, count only for 0. */
    private static float[] bounds(List<Part> parts, float area) {
        float[] box = {Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        var at = new Vector3f();
        for (var part : parts) {
            if (area > 0 && (part.area < area || thin(part, parts))) continue;
            for (var corner : part.seen) {
                Picture.VIEW.transform(corner, at);
                box[0] = Math.min(box[0], at.x);
                box[1] = Math.min(box[1], at.y);
                box[2] = Math.max(box[2], at.x);
                box[3] = Math.max(box[3], at.y);
            }
        }
        return box;
    }

    private static float largest(List<Part> parts) {
        float most = 0;
        for (var part : parts) if (part.area > most && !thin(part, parts)) most = part.area;
        return most;
    }

    /** Whether it is one side of a plane, with the other in the same place. A model of very many faces would take too long to compare. */
    private static boolean thin(Part part, List<Part> parts) {
        if (parts.size() > 5_000) return false;
        for (var other : parts) if (other != part && Math.abs(other.area - part.area) < 1e-5 && other.middle.distanceSquared(part.middle) < 4e-6) return true;
        return false;
    }

    /** How far a face turned, by the edge that turned most. */
    private static float turn(Vector3f[] from, Vector3f[] to) {
        float most = 0;
        if (from.length != to.length) return most;
        for (int i = 0; i < from.length; i++) {
            int next = (i + 1) % from.length;
            Vector3f before = new Vector3f(from[next]).sub(from[i]), after = new Vector3f(to[next]).sub(to[i]);
            if (before.lengthSquared() > 1e-8 && after.lengthSquared() > 1e-8) most = Math.max(most, before.angle(after));
        }
        return most;
    }

    /** A face as it was drawn with its texture's pixels, or null when nothing of it shows. */
    private static Part part(Raw raw, boolean turns, Map<Identifier, Optional<Pixels>> textures, Map<Identifier, Optional<TextureAtlas>> atlases) {
        for (var corner : raw.at) if (!corner.isFinite()) return null;
        var texture = raw.texture;
        float[] u = raw.u, v = raw.v;
        Pixels pixels;
        var atlas = atlases.computeIfAbsent(texture, id -> Optional.ofNullable(atlas(id))).orElse(null);
        if (atlas != null) {
            // An atlas holds many textures, and the face is on one of them.
            float middleU = 0, middleV = 0;
            for (int i = 0; i < u.length; i++) { middleU += u[i] / u.length; middleV += v[i] / v.length; }
            TextureAtlasSprite on = null;
            for (var sprite : atlas.getTextures().values())
                if (middleU >= sprite.getU0() && middleU <= sprite.getU1() && middleV >= sprite.getV0() && middleV <= sprite.getV1()) { on = sprite; break; }
            if (on == null) return null;
            for (int i = 0; i < u.length; i++) {
                u[i] = Math.clamp((u[i] - on.getU0()) / (on.getU1() - on.getU0()), 0, 1);
                v[i] = Math.clamp((v[i] - on.getV0()) / (on.getV1() - on.getV0()), 0, 1);
            }
            var sprite = on;
            pixels = textures.computeIfAbsent(on.contents().name().withPrefix("sprite/"), name -> Optional.of(Pixels.of(sprite))).orElseThrow();
        } else pixels = textures.computeIfAbsent(texture, id -> Optional.ofNullable(read(id))).orElse(null);
        if (pixels == null) return null;
        var face = new Face(raw.at, u, v, raw.color, pixels, raw.bright, raw.front);
        var seen = seen(face);
        if (seen == null) return null;
        var box = seen.box;
        var middle = new Vector3f();
        for (var corner : box) middle.add(corner.x / box.length, corner.y / box.length, corner.z / box.length);
        float area = new Vector3f(box[1]).sub(box[0]).cross(new Vector3f(box[2]).sub(box[1])).length();
        // The sides of a box without thickness, as flat parts are.
        if (area < 1e-8) return null;
        return new Part(face, seen.edge, area, middle, turns);
    }

    /** What shows of a face: the corners of the box around it, and those of its own edge, which can be far inside the box's. */
    private record Seen(Vector3f[] box, Vector3f[] edge) {
        Seen(Vector3f[] all) { this(all, all); }
    }

    /** The part of a face its texture isn't clear on, or null when it is clear all over. */
    private static Seen seen(Face face) {
        if (!face.even()) return new Seen(face.at());
        float[] u = face.u(), v = face.v();
        if (Math.abs((u[1] - u[0]) * (v[3] - v[0]) - (u[3] - u[0]) * (v[1] - v[0])) < 1e-9) return new Seen(face.at());
        var texture = face.texture();
        int width = texture.width(), height = texture.height();
        float left = Math.min(Math.min(u[0], u[1]), Math.min(u[2], u[3])), right = Math.max(Math.max(u[0], u[1]), Math.max(u[2], u[3])),
            top = Math.min(Math.min(v[0], v[1]), Math.min(v[2], v[3])), bottom = Math.max(Math.max(v[0], v[1]), Math.max(v[2], v[3]));
        // Repeated over and over, as a beam's is.
        if (!(right - left <= 2 && bottom - top <= 2)) return new Seen(face.at());
        // From its first pixel that shows to its last, row by row, with rows alike as one: left, top, right, bottom.
        var rows = new ArrayList<int[]>();
        for (int y = (int) Math.floor(top * height + 0.01F); y < bottom * height - 0.01F; y++) {
            int from = Integer.MAX_VALUE, to = Integer.MIN_VALUE;
            for (int x = (int) Math.floor(left * width + 0.01F); x < right * width - 0.01F; x++) if (texture.at(x, y) >>> 24 > Picture.CUT) {
                from = Math.min(from, x);
                to = x + 1;
            }
            if (to < from) continue;
            var last = rows.isEmpty() ? null : rows.getLast();
            if (last != null && last[0] == from && last[2] == to && last[3] == y) last[3] = y + 1;
            else rows.add(new int[]{from, y, to, y + 1});
        }
        if (rows.isEmpty()) return null;
        int[] box = rows.getFirst().clone();
        var edge = new ArrayList<Vector3f>();
        for (int[] row : rows) {
            box[0] = Math.min(box[0], row[0]);
            box[2] = Math.max(box[2], row[2]);
            box[3] = row[3];
            edge.addAll(List.of(corners(face, row, left, top, right, bottom)));
        }
        return new Seen(corners(face, box, left, top, right, bottom), edge.toArray(Vector3f[]::new));
    }

    /** Where the corners of this box of its texture's pixels are on a face that has the texture between these edges. */
    private static Vector3f[] corners(Face face, int[] box, float left, float top, float right, float bottom) {
        float[] u = face.u(), v = face.v();
        float au = u[1] - u[0], av = v[1] - v[0], bu = u[3] - u[0], bv = v[3] - v[0], det = au * bv - bu * av;
        float width = face.texture().width(), height = face.texture().height();
        left = Math.max(left, box[0] / width);
        top = Math.max(top, box[1] / height);
        right = Math.min(right, box[2] / width);
        bottom = Math.min(bottom, box[3] / height);
        float[] us = {left, right, right, left}, vs = {top, top, bottom, bottom};
        var corners = new Vector3f[4];
        for (int i = 0; i < 4; i++) {
            float du = us[i] - u[0], dv = vs[i] - v[0], a = (du * bv - dv * bu) / det, b = (dv * au - du * av) / det;
            corners[i] = new Vector3f(face.at()[0]).add(new Vector3f(face.at()[1]).sub(face.at()[0]).mul(a)).add(new Vector3f(face.at()[3]).sub(face.at()[0]).mul(b));
        }
        return corners;
    }

    // --- its renderer

    /** A face as the renderer gives it. */
    private record Raw(Identifier texture, Vector3f[] at, float[] u, float[] v, int color, boolean bright, boolean front) {}

    /** Everything its renderer draws, in order, standing still with its head turned this far to the side. */
    private static List<Raw> draw(LivingEntity mob, float aside) {
        var dispatcher = Minecraft.getInstance().getEntityRenderDispatcher();
        // Past the pose some mobs start in.
        mob.tickCount = 40;
        mob.setYRot(180);
        mob.yRotO = mob.yBodyRot = mob.yBodyRotO = 180;
        mob.yHeadRot = mob.yHeadRotO = 180 + aside;
        mob.setXRot(0);
        mob.xRotO = 0;
        //? if >=26.3 {
        var state = dispatcher.getRenderer(mob).createRenderState(mob, 1);
        state.shadowPieces.clear();
        state.outlineColor = 0;
        state.lightCoords = BRIGHT;
        var camera = new CameraRenderState();
        camera.orientation = CAMERA;
        var notes = new Notes();
        dispatcher.submit(state, camera, 0, 0, 0, new PoseStack(), notes);
        notes.orders.values().forEach(Notes.Order::rest);
        notes.pens.sort(Comparator.comparingInt(pen -> pen.order));
        var pens = notes.pens;
        //?} else {
        /*var pens = new ArrayList<Pen>();
        @SuppressWarnings("unchecked") var renderer = (EntityRenderer<LivingEntity>) dispatcher.getRenderer(mob);
        var camera = new Quaternionf(dispatcher.cameraOrientation());
        dispatcher.overrideCameraOrientation(new Quaternionf(CAMERA));
        try {
            renderer.render(mob, 180, 1, new PoseStack(), type -> {
                var pen = new Pen(type, 0);
                pens.add(pen);
                return pen;
            }, BRIGHT);
        } finally { dispatcher.overrideCameraOrientation(camera); }
        *///?}
        var faces = new ArrayList<Raw>();
        for (var pen : pens) pen.faces(faces);
        return faces;
    }

    private static final int BRIGHT = 0xF000F0;
    // Where it is seen from, for the parts of some mobs that turn to face you.
    private static final Quaternionf CAMERA = new Quaternionf().setFromNormalized(new Matrix3f(Picture.VIEW).transpose());

    /** Takes down what is drawn with one render type, as the vertices come. */
    private static final class Pen implements VertexConsumer {
        private static final int NUMBERS = 5;
        final int order;
        private final Identifier texture;
        private final int corners;
        private final boolean bright, front;
        private float[] numbers = new float[NUMBERS * 24];
        private int[] colors = new int[24];
        private int count;

        Pen(RenderType type, int order) {
            // Written as RenderType[name:everything about it].
            String name = type.toString();
            name = name.substring(0, name.indexOf(':') < 0 ? name.length() : name.indexOf(':'));
            this.order = order;
            // An enchantment's shine is drawn over the faces again, an outline around them, and a name above.
            texture = name.contains("glint") || name.contains("outline") || name.matches(".*[\\[_]text(_.*)?") ? null : texture(type);
            bright = name.contains("eyes") || name.contains("emissive");
            front = oneSided(type);
            corners = switch (type./*? if >=26.3 {*/primitiveTopology/*?} else {*//*mode*//*?}*/()) { case QUADS -> 4; case TRIANGLES -> 3; default -> 0; };
        }

        //? if >=26.3 {
        /** Takes down a block's or item's faces, which are on this atlas. */
        Pen(Identifier atlas, int order) {
            this.order = order;
            texture = atlas;
            bright = false;
            front = true;
            corners = 4;
        }
        //?}

        void faces(List<Raw> out) {
            if (texture == null || corners == 0) return;
            for (int first = 0; first + corners <= count; first += corners) {
                var at = new Vector3f[corners];
                float[] u = new float[corners], v = new float[corners];
                for (int i = 0; i < corners; i++) {
                    int from = (first + i) * NUMBERS;
                    at[i] = new Vector3f(numbers[from], numbers[from + 1], numbers[from + 2]);
                    u[i] = numbers[from + 3];
                    v[i] = numbers[from + 4];
                }
                out.add(new Raw(texture, at, u, v, colors[first], bright, front));
            }
        }

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            if (count == colors.length) {
                colors = java.util.Arrays.copyOf(colors, count * 2);
                numbers = java.util.Arrays.copyOf(numbers, count * 2 * NUMBERS);
            }
            int at = count * NUMBERS;
            numbers[at] = x;
            numbers[at + 1] = y;
            numbers[at + 2] = z;
            colors[count++] = -1;
            return this;
        }

        @Override public VertexConsumer setColor(int r, int g, int b, int a) {
            if (count > 0) colors[count - 1] = (a & 0xFF) << 24 | (r & 0xFF) << 16 | (g & 0xFF) << 8 | b & 0xFF;
            return this;
        }

        @Override public VertexConsumer setUv(float u, float v) {
            if (count > 0) {
                numbers[count * NUMBERS - 2] = u;
                numbers[count * NUMBERS - 1] = v;
            }
            return this;
        }

        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        //? if >=26.3 {
        @Override public VertexConsumer setColor(int color) {
            if (count > 0) colors[count - 1] = color;
            return this;
        }
        @Override public VertexConsumer setUv3(float u, float v) { return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
        //?}
    }

    //? if >=26.3 {
    /** Where renderers hand in what they draw. What isn't taken down here, such as shadows and names, is let go with it. */
    private static final class Notes extends SubmitNodeStorage {
        final List<Pen> pens = new ArrayList<>();
        private final Map<Integer, Order> orders = new HashMap<>();

        @Override public SubmitNodeCollection order(int order) { return orders.computeIfAbsent(order, Order::new); }

        private final class Order extends SubmitNodeCollection {
            private final int order;
            private final QuadInstance quads = new QuadInstance();

            Order(int order) {
                super(false, new TranslucentFeatureRenderPhase());
                this.order = order;
            }

            private Pen pen(Pen pen) {
                pens.add(pen);
                return pen;
            }

            /** Takes down what a renderer handed to a phase of the frame itself. */
            void rest() {
                for (var phase : allPhases()) phase.sortInto((submit, ordered) -> { if (submit instanceof ModelFeatureRenderer.Submit<?> model) model(model); });
            }

            private <S> void model(ModelFeatureRenderer.Submit<S> submit) {
                var pose = new PoseStack();
                pose.last().set(submit.pose());
                submitModel(submit.model(), submit.state(), pose, submit.renderType(), submit.lightCoords(), submit.overlayCoords(), submit.tintedColor(), submit.uvMapping(), 0);
            }

            // As ModelFeatureRenderer draws it.
            @Override public <S> void submitModel(Model<? super S> model, S state, PoseStack pose, RenderType type, int light, int overlay, int tint,
                                                  UvMapping mapping, int outline) {
                var pen = pen(new Pen(type, order));
                model.setupAnim(state);
                var visible = ClientHooks.updateModelVisibility(model, state);
                try { model.renderToBuffer(pose, mapping == null ? pen : mapping.wrap(pen), light, overlay, tint); }
                finally { ClientHooks.resetVisibility(visible); }
            }

            @Override public void submitCustomGeometry(PoseStack pose, RenderType type, CustomGeometryRenderer renderer) {
                renderer.render(pose.last(), pen(new Pen(type, order)));
            }

            @Override public void submitBlockModel(PoseStack pose, RenderType type, List<BlockStateModelPart> parts, int[] tints, int light, int overlay, int outline) {
                block(pose, parts, tints);
            }

            @Override public void submitMultiLayerBlockModel(PoseStack pose, List<BlockStateModelPart> parts, boolean translucent, int[] tints, int light, int overlay, int outline) {
                block(pose, parts, tints);
            }

            @Override public void submitItem(PoseStack pose, ItemDisplayContext context, int light, int overlay, int outline, int[] tints, ItemQuads item, ItemStackRenderState.FoilType foil) {
                quads(pose, item.all(), tints);
            }

            private void block(PoseStack pose, List<BlockStateModelPart> parts, int[] tints) {
                for (var part : parts) {
                    for (var side : Direction.values()) quads(pose, part.getQuads(side), tints);
                    quads(pose, part.getQuads(null), tints);
                }
            }

            private void quads(PoseStack pose, List<BakedQuad> all, int[] tints) {
                for (var quad : all) {
                    int tint = quad.materialInfo().tintIndex();
                    quads.setColor(tint >= 0 && tint < tints.length ? tints[tint] : -1);
                    pen(new Pen(quad.materialInfo().sprite().atlasLocation(), order)).putBakedQuad(pose.last(), quad, quads);
                }
            }
        }
    }
    //?}

    // --- its textures

    /** The texture a render type draws with, or null for none. */
    private static Identifier texture(RenderType type) {
        //? if >=26.3 {
        var texture = type.state.textures.get("Sampler0");
        return texture == null ? null : texture.location();
        //?} else
        //return type instanceof RenderType.CompositeRenderType composite ? composite.state.textureState.cutoutTexture().orElse(null) : null;
    }

    /** Whether a render type leaves out the faces that point away. */
    private static boolean oneSided(RenderType type) {
        //? if >=26.4 {
        return type.nonOitPipeline.isCull();
        //?} else if >=26.3 {
        /*return type.pipeline().isCull();
        *///?} else
        //return type instanceof RenderType.CompositeRenderType composite && composite.state.cullState != RenderType.NO_CULL;
    }

    private static TextureAtlas atlas(Identifier texture) {
        //? if >=26.3 {
        var found = new TextureAtlas[1];
        Minecraft.getInstance().getAtlasManager().forEach((id, atlas) -> { if (atlas.location().equals(texture)) found[0] = atlas; });
        return found[0];
        //?} else
        //return Minecraft.getInstance().getTextureManager().getTexture(texture, null) instanceof TextureAtlas atlas ? atlas : null;
    }

    /** The texture's pixels, or null when they can't be read. */
    private static Pixels read(Identifier texture) {
        try { return Pixels.read(texture); }
        catch (java.io.IOException notAFile) {
            //? if >=26.3 {
            return null;
            //?} else {
            /*// Some mods load textures of their own, which only the graphics card has.
            var loaded = Minecraft.getInstance().getTextureManager().getTexture(texture, null);
            if (loaded == null) return null;
            RenderSystem.bindTexture(loaded.getId());
            int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH), height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
            if (width <= 0 || height <= 0 || width > 4096 || height > 4096) return null;
            try (var image = new NativeImage(width, height, false)) {
                image.downloadTexture(0, false);
                return Pixels.of(image);
            }
            *///?}
        }
    }
}
