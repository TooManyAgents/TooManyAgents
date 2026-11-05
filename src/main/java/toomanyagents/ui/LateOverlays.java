package toomanyagents.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Translucent overlays above entities, drawn once every entity and block entity has been. Drawn among entities, one
 * would hide whatever happened to render after it, such as a screen behind a speech bubble.
 */
public final class LateOverlays {
    private static final List<Consumer<MultiBufferSource>> pending = new ArrayList<>();
    private static boolean inLevel;

    public static void register() {
        NeoForge.EVENT_BUS.addListener(LateOverlays::stage);
    }

    /** Defers the drawing while the level renders; anywhere else, such as an entity in a GUI, draws now. */
    static void draw(MultiBufferSource buffers, Consumer<MultiBufferSource> draw) {
        if (inLevel) pending.add(draw);
        else draw.accept(buffers);
    }

    private static void stage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) inLevel = true;
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) return;
        inLevel = false;
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        for (var draw : pending) draw.accept(buffers);
        pending.clear();
        buffers.endLastBatch();
    }

    private LateOverlays() {}
}
