package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.List;
import org.joml.Matrix4f;
import net.neoforged.neoforge.client.model.QuadTransformers;
import com.mojang.math.Transformation;
import java.util.Map;
import java.util.HashMap;
import javax.annotation.Nullable;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.item.ItemProperties;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.model.BakedModelWrapper;
import toomanyagents.stations.Stations;
import toomanyagents.stations.SummoningBow;

/**
 * Draws only the summoning bow's layers that its stack shows, and turns its chain and mark as BowSway rocks them while
 * it's held. Tinting the other layers invisible isn't enough: they still write depth, and the marks' differing outlines
 * cut holes in the shown one.
 */
public final class BowModel extends BakedModelWrapper<BakedModel> {
    /**
     * Where each frame's chain hangs from, in texels from the sprite's top left: the arrow's tip. Every frame shares one
     * mark texture, drawn hanging from a tip at MARK_TIP, and moved to the frame's tip here.
     */
    private static final int[][] PIVOTS = {{7, 1}, {6, 2}, {5, 3}};
    private static final int[] MARK_TIP = {8, 2};
    // Marks' quads turned by each angle and frame, made once a model bake.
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
                ItemProperties.register(item, ResourceLocation.fromNamespaceAndPath("too_many_agents", "pulling"),
                    (stack, level, entity, seed) -> BowSway.frame(entity, stack) > 0 ? 1 : 0);
                ItemProperties.register(item, ResourceLocation.fromNamespaceAndPath("too_many_agents", "pull"),
                    (stack, level, entity, seed) -> BowSway.frame(entity, stack) == 2 ? 1 : 0);
                ItemProperties.register(item, ResourceLocation.fromNamespaceAndPath("too_many_agents", "charge"),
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

    /** Only a bow in hand swings; in a slot, on the ground or in a frame it lies still. */
    @Override public BakedModel applyTransform(ItemDisplayContext context, PoseStack pose, boolean leftHand) {
        boolean held = context.firstPerson() || context == ItemDisplayContext.THIRD_PERSON_LEFT_HAND || context == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
        return new BowModel(originalModel.applyTransform(context, pose, leftHand), null, frame, held ? degrees : 0);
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

    /**
     * The quad moved up to the arrow's tip and turned in the sprite's plane about it, a touch thicker so it covers the limb
     * it crosses.
     */
    private BakedQuad turned(BakedQuad quad) {
        return TURNED.computeIfAbsent(degrees * 4 + frame, key -> new HashMap<>()).computeIfAbsent(quad, original -> {
            float x = (PIVOTS[frame][0] + 0.5F) / 16, y = 1 - (PIVOTS[frame][1] + 0.5F) / 16;
            var turn = new Matrix4f().translate(x, y, 0.5F).rotateZ((float) Math.toRadians(degrees)).scale(1, 1, 1.05F).translate(-x, -y, -0.5F)
                .translate((PIVOTS[frame][0] - MARK_TIP[0]) / 16F, (MARK_TIP[1] - PIVOTS[frame][1]) / 16F, 0);
            return QuadTransformers.applying(new Transformation(turn)).process(original);
        });
    }
}
