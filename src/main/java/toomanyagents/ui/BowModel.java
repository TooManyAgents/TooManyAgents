package toomanyagents.ui;

import com.mojang.math.Transformation;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import org.joml.Matrix4f;
import toomanyagents.stations.SummoningBow;
//? if >=26.3 {
import com.google.common.base.Suppliers;
import com.mojang.serialization.MapCodec;
import java.util.ArrayList;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.ModelRenderProperties;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.cuboid.ItemModelGenerator;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.world.entity.ItemOwner;
//? if <26.4
//import net.neoforged.neoforge.client.event.RegisterItemModelsEvent;
import net.neoforged.neoforge.client.model.quad.QuadTransforms;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;
//?} else {
/*import com.mojang.blaze3d.vertex.PoseStack;
import javax.annotation.Nullable;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.item.ItemProperties;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import net.neoforged.neoforge.client.model.QuadTransformers;
import toomanyagents.stations.Stations;
*///?}

/**
 * Draws only the summoning bow's layers that its stack shows, and turns its chain and mark as BowSway rocks them while
 * it's held. Tinting the other layers invisible isn't enough: they still write depth, and the marks' differing outlines
 * cut holes in the shown one.
 */
//? if >=26.3 {
public final class BowModel implements ItemModel {
//?} else {
/*public final class BowModel extends BakedModelWrapper<BakedModel> {
*///?}
    /**
     * Where each frame's chain hangs from, in texels from the sprite's top left: the arrow's tip. Every frame shares one
     * mark texture, drawn hanging from a tip at MARK_TIP, and moved to the frame's tip here.
     */
    private static final int[][] PIVOTS = {{7, 1}, {6, 2}, {5, 3}};
    private static final int[] MARK_TIP = {8, 2};

    //? if >=26.3 {
    // The bow's sprites: at rest, drawing, drawn, then drawn with each charge.
    private final List<Sprite> sprites;
    private final Matrix4fc transformation;

    private BowModel(List<Sprite> sprites, Matrix4fc transformation) {
        this.sprites = sprites;
        this.transformation = transformation;
    }

    public static void register(IEventBus modBus) {
        //? if >=26.4 {
        var types = net.neoforged.neoforge.registries.DeferredRegister.create(net.minecraft.client.core.registries.ClientRegistries.ITEM_MODEL_TYPE, "too_many_agents");
        types.register("summoning_bow", () -> Unbaked.CODEC);
        types.register(modBus);
        //?} else {
        /*modBus.addListener((RegisterItemModelsEvent event) ->
            event.register(Identifier.fromNamespaceAndPath("too_many_agents", "summoning_bow"), Unbaked.CODEC));
        *///?}
    }

    /** The bow's item model, named by its sprite at rest; the other sprites' models add a suffix to it. */
    public record Unbaked(Identifier model) implements ItemModel.Unbaked {
        static final MapCodec<Unbaked> CODEC = Identifier.CODEC.fieldOf("model").xmap(Unbaked::new, Unbaked::model);

        // Drawn like a vanilla bow, but fully drawn sooner (SummoningBow.DRAW), then charged a slot at a time.
        private List<Identifier> models() {
            var charged = IntStream.rangeClosed(1, 8).mapToObj(charge -> "_drawn_" + charge);
            return Stream.concat(Stream.of("", "_drawing", "_drawn"), charged).map(model::withSuffix).toList();
        }

        @Override public MapCodec<Unbaked> type() { return CODEC; }

        @Override public void resolveDependencies(ResolvableModel.Resolver resolver) { models().forEach(resolver::markDependency); }

        @Override public ItemModel bake(ItemModel.BakingContext context, Matrix4fc transformation) {
            var baker = context.blockModelBaker();
            var models = models();
            var sprites = IntStream.range(0, models.size()).mapToObj(i -> Sprite.bake(baker, baker.getModel(models.get(i)), Math.min(i, 2))).toList();
            return new BowModel(sprites, transformation);
        }
    }

    /**
     * One sprite's quads by layer, how it is drawn, and its looks made so far: its quads for each mark and turn.
     * frame is the sprite's frame for BowSway.
     */
    private static final class Sprite {
        private record Look(int mark, int degrees) {}
        private final int frame;
        private final List<List<BakedQuad>> layers;
        private final ModelRenderProperties properties;
        private final Supplier<Vector3fc[]> extents;
        private final boolean animated;
        private final Map<Look, ItemQuads> looks = new HashMap<>();

        private Sprite(int frame, List<List<BakedQuad>> layers, ModelRenderProperties properties, boolean animated) {
            this.frame = frame;
            this.layers = layers;
            this.properties = properties;
            this.animated = animated;
            var all = layers.stream().flatMap(List::stream).toList();
            this.extents = Suppliers.memoize(() -> CuboidItemModelWrapper.computeExtents(all));
        }

        /** Each layerN texture extruded as a generated item's layers are, its quads tinted by layer N. */
        static Sprite bake(ModelBaker baker, ResolvedModel model, int frame) {
            var slots = model.getTopTextureSlots();
            List<List<BakedQuad>> layers = new ArrayList<>();
            boolean animated = false;
            for (Material material; (material = slots.getMaterial("layer" + layers.size())) != null; ) {
                var key = new ItemModelGenerator.ItemLayerKey(baker.materials().get(material, model), BlockModelRotation.IDENTITY, layers.size());
                var quads = baker.compute(key);
                animated |= quads.hasMaterialFlag(BakedQuad.FLAG_ANIMATED);
                layers.add(quads.getAll());
            }
            return new Sprite(frame, layers, ModelRenderProperties.fromResolvedModel(baker, model, slots), animated);
        }

        ItemQuads look(int mark, int degrees) {
            return looks.computeIfAbsent(new Look(mark, degrees), look -> {
                var shown = new ArrayList<BakedQuad>();
                var turn = new Transformation(turn(frame, degrees));
                for (int layer = 0; layer < layers.size(); layer++) {
                    if (!SummoningBow.shows(mark, layer)) continue;
                    for (var quad : layers.get(layer)) shown.add(SummoningBow.swings(layer) ? QuadTransforms.applyTransformation(quad, turn) : quad);
                }
                return ItemQuads.split(shown);
            });
        }
    }

    @Override public void update(ItemStackRenderState output, ItemStack stack, ItemModelResolver resolver, ItemDisplayContext context,
                                 @Nullable ClientLevel level, @Nullable ItemOwner owner, int seed) {
        var entity = owner == null ? null : owner.asLivingEntity();
        int frame = BowSway.frame(entity, stack), mark = SummoningBow.mark(stack);
        int degrees = entity != null && held(context) ? BowSway.degrees(entity, stack) : 0;
        var sprite = sprites.get(frame < 2 ? frame : 2 + BowCasting.lit(entity));
        output.appendModelIdentityElement(sprite);
        output.appendModelIdentityElement(mark);
        output.appendModelIdentityElement(degrees);
        var layer = output.newLayer();
        if (stack.hasFoil()) {
            layer.setFoilType(ItemStackRenderState.FoilType.STANDARD);
            output.setAnimated();
            output.appendModelIdentityElement(ItemStackRenderState.FoilType.STANDARD);
        }
        for (int i = 0; i < sprite.layers.size(); i++) {
            int tint = SummoningBow.tint(stack, i);
            layer.tintLayers().add(tint);
            output.appendModelIdentityElement(tint);
        }
        layer.setExtents(sprite.extents);
        layer.setLocalTransform(transformation);
        sprite.properties.applyToLayer(layer, context);
        layer.setQuads(sprite.look(mark, degrees));
        if (sprite.animated) output.setAnimated();
    }
    //?} else {
    /*// Marks' quads turned by each angle and frame, made once a model bake.
    private static final Map<Integer, Map<BakedQuad, BakedQuad>> TURNED = new HashMap<>();
    private final ItemStack stack;
    private final int frame, degrees;

    private BowModel(BakedModel model, @Nullable ItemStack stack, int frame, int degrees) {
        super(model);
        this.stack = stack;
        this.frame = frame;
        this.degrees = degrees;
    }

    public static void register(IEventBus modBus) {
        // Drawn like a vanilla bow, but fully drawn sooner (SummoningBow.DRAW), then charged a slot at a time.
        modBus.addListener((FMLClientSetupEvent event) -> event.enqueueWork(() -> {
            for (var bow : Stations.BOWS) {
                var item = bow.get();
                ItemProperties.register(item, Identifier.fromNamespaceAndPath("too_many_agents", "pulling"),
                    (stack, level, entity, seed) -> BowSway.frame(entity, stack) > 0 ? 1 : 0);
                ItemProperties.register(item, Identifier.fromNamespaceAndPath("too_many_agents", "pull"),
                    (stack, level, entity, seed) -> BowSway.frame(entity, stack) == 2 ? 1 : 0);
                ItemProperties.register(item, Identifier.fromNamespaceAndPath("too_many_agents", "charge"),
                    (stack, level, entity, seed) -> BowSway.frame(entity, stack) == 2 ? BowCasting.lit(entity) : 0);
            }
        }));
        modBus.addListener((ModelEvent.ModifyBakingResult event) -> Stations.BOWS.forEach(bow -> event.getModels()
            .computeIfPresent(ModelResourceLocation.inventory(bow.getId()), (key, model) -> new BowModel(model, null, 0, 0))));
        modBus.addListener((ModelEvent.BakingCompleted event) -> TURNED.clear());
    }

    // Stay wrapped through the frame overrides and the held or icon perspective, until the item renderer asks for passes.
    private final ItemOverrides overrides = new ItemOverrides() {
        @Override public BakedModel resolve(BakedModel model, ItemStack stack, @Nullable ClientLevel level, @Nullable LivingEntity entity, int seed) {
            return new BowModel(originalModel.getOverrides().resolve(originalModel, stack, level, entity, seed), null,
                BowSway.frame(entity, stack), entity == null ? 0 : BowSway.degrees(entity, stack));
        }
    };

    @Override public ItemOverrides getOverrides() { return overrides; }

    @Override public BakedModel applyTransform(ItemDisplayContext context, PoseStack pose, boolean leftHand) {
        return new BowModel(originalModel.applyTransform(context, pose, leftHand), null, frame, held(context) ? degrees : 0);
    }

    @Override public List<BakedModel> getRenderPasses(ItemStack stack, boolean fabulous) {
        return originalModel.getRenderPasses(stack, fabulous).stream().<BakedModel>map(pass -> new BowModel(pass, stack, frame, degrees)).toList();
    }

    @Override public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource random) {
        var quads = originalModel.getQuads(state, side, random);
        if (stack == null) return quads;
        int mark = SummoningBow.mark(stack);
        return quads.stream().filter(quad -> SummoningBow.shows(mark, quad.getTintIndex()))
            .map(quad -> SummoningBow.swings(quad.getTintIndex()) ? turned(quad) : quad).toList();
    }

    private BakedQuad turned(BakedQuad quad) {
        return TURNED.computeIfAbsent(degrees * 4 + frame, key -> new HashMap<>())
            .computeIfAbsent(quad, original -> QuadTransformers.applying(new Transformation(turn(frame, degrees))).process(original));
    }
    *///?}

    /** Only a bow in hand swings; in a slot, on the ground or in a frame it lies still. */
    private static boolean held(ItemDisplayContext context) {
        return context.firstPerson() || context == ItemDisplayContext.THIRD_PERSON_LEFT_HAND || context == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
    }

    /**
     * Moves a mark's quad up to the arrow's tip and turns it in the sprite's plane about it, a touch thicker so it covers
     * the limb it crosses.
     */
    private static Matrix4f turn(int frame, int degrees) {
        float x = (PIVOTS[frame][0] + 0.5F) / 16, y = 1 - (PIVOTS[frame][1] + 0.5F) / 16;
        return new Matrix4f().translate(x, y, 0.5F).rotateZ((float) Math.toRadians(degrees)).scale(1, 1, 1.05F).translate(-x, -y, -0.5F)
            .translate((PIVOTS[frame][0] - MARK_TIP[0]) / 16F, (MARK_TIP[1] - PIVOTS[frame][1]) / 16F, 0);
    }
}
