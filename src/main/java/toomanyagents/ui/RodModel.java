package toomanyagents.ui;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.List;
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
import toomanyagents.stations.SummoningRod;

/**
 * Draws only the summoning rod's layers that its stack shows.
 * Tinting the others invisible isn't enough: they still write depth, and the heads' differing outlines cut holes in the shown one.
 */
public final class RodModel extends BakedModelWrapper<BakedModel> {
    private final ItemStack stack;

    private RodModel(BakedModel model, @Nullable ItemStack stack) {
        super(model);
        this.stack = stack;
    }

    public static void register(IEventBus modBus) {
        // The bare rod's icon crops further down the shaft.
        modBus.addListener((FMLClientSetupEvent event) -> event.enqueueWork(() -> ItemProperties.register(Stations.SUMMONING_ROD.get(),
            ResourceLocation.fromNamespaceAndPath("too_many_agents", "no_provider"), (stack, level, entity, seed) -> SummoningRod.provider(stack) == 0 ? 1 : 0)));
        var rod = ModelResourceLocation.inventory(ResourceLocation.fromNamespaceAndPath("too_many_agents", "summoning_rod"));
        modBus.addListener((ModelEvent.ModifyBakingResult event) -> event.getModels().computeIfPresent(rod, (key, model) -> new RodModel(model, null)));
    }

    // Stay wrapped through the no-provider override and the held or icon perspective, until the item renderer asks for passes.
    @Override public ItemOverrides getOverrides() {
        return new ItemOverrides() {
            @Override public BakedModel resolve(BakedModel model, ItemStack stack, @Nullable ClientLevel level, @Nullable LivingEntity entity, int seed) {
                return new RodModel(originalModel.getOverrides().resolve(originalModel, stack, level, entity, seed), null);
            }
        };
    }

    @Override public BakedModel applyTransform(ItemDisplayContext context, PoseStack pose, boolean leftHand) {
        return new RodModel(originalModel.applyTransform(context, pose, leftHand), null);
    }

    @Override public List<BakedModel> getRenderPasses(ItemStack stack, boolean fabulous) {
        return originalModel.getRenderPasses(stack, fabulous).stream().<BakedModel>map(pass -> new RodModel(pass, stack)).toList();
    }

    @Override public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource random) {
        var quads = originalModel.getQuads(state, side, random);
        return stack == null ? quads : quads.stream().filter(quad -> SummoningRod.shows(stack, quad.getTintIndex())).toList();
    }
}
