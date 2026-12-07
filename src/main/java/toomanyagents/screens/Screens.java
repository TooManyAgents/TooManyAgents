package toomanyagents.screens;

import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Screen entities and items. A screen's page shows only on its owner's client (ScreenViews); everyone else sees a blank,
 * inert panel with its name, or while its owner shares it, a picture of the page or a copy of their own (ScreenStream).
 */
public final class Screens {
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("too_many_agents");
    private static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(Registries.ENTITY_TYPE, "too_many_agents");

    /** A screen in an inventory carries nothing: each placement starts blank, with a fresh id and name. */
    public static final DeferredItem<Item> ITEM = ITEMS.registerItem("screen", properties -> new Item(properties) {
        @Override public InteractionResult useOn(UseOnContext context) {
            if (context.getHand() != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
            if (context.getLevel().isClientSide()) ScreenPlacement.start(context.getClickedPos(), context.getClickedFace());
            else if (context.getPlayer() instanceof ServerPlayer player && ScreenServer.refused(player)) return InteractionResult.FAIL;
            //? if >=26.3 {
            return InteractionResult.SUCCESS;
            //?} else
            //return InteractionResult.sidedSuccess(context.getLevel().isClientSide());
        }
    });
    public static final DeferredHolder<EntityType<?>, EntityType<ScreenEntity>> ENTITY = ENTITIES.register("screen",
        () -> EntityType.Builder.<ScreenEntity>of(ScreenEntity::new, MobCategory.MISC).sized(0.5F, 0.5F)
            .clientTrackingRange(10).updateInterval(Integer.MAX_VALUE).build(toomanyagents.Compat.entityId("screen")));

    private Screens() {}

    /** What the settings show for the browser screens use, and the button that downloads it when one is needed. */
    public record Browser(String state, String download) {}

    public static Browser browser() {
        if (Chromium.phase() == Chromium.Phase.STARTING) return new Browser(Chromium.progress(), null);
        if (Chromium.phase() == Chromium.Phase.READY) return new Browser("Running", null);
        if (Chromium.retryable()) return new Browser("Could not download", "Try again");
        if (Chromium.phase() == Chromium.Phase.FAILED) return new Browser("Could not start", null);
        return switch (Chromium.download()) {
            case NONE -> new Browser("Downloaded", null);
            case INSTALL -> new Browser("Not downloaded", "Download");
            case UPDATE -> new Browser("Needs an update", "Download update");
        };
    }

    public static void downloadBrowser() { Chromium.agree(); }

    /** The bytes of sign-ins, site data, history and cache screens keep. Reads the disk. */
    public static long browsingDataSize() { return Chromium.browsingDataSize(); }

    /** Clears them, and answers whether some wait for Minecraft's next start: cookies go at once. */
    public static boolean clearBrowsingData() throws java.io.IOException { return Chromium.clearBrowsingData(); }

    /** Whether cleared browsing data waits for Minecraft's next start. */
    public static boolean clearWaiting() { return Chromium.clearWaiting(); }

    public static void register(IEventBus modBus) {
        ITEMS.register(modBus);
        ENTITIES.register(modBus);
        modBus.addListener((BuildCreativeModeTabContentsEvent event) -> {
            if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) event.accept(ITEM);
        });
        // Leases run out on the server's clock.
        toomanyagents.Contained.listen(ServerTickEvent.Post.class, event -> {
            if (event.getServer().getTickCount() % 10 == 0) ScreenIndex.get(event.getServer()).expire(event.getServer());
        });
    }
}
