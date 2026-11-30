// 1.21.1 only: 26.3 orders nametags itself, after the level and sorted through walls.
//? if <26.3 {
/*package toomanyagents.ui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;

/^*
 * Translucent overlays above entities, drawn once every entity and block entity has been. Drawn among entities, one
 * would hide whatever happened to render after it, such as a screen behind a nametag.
 *
 * <p>The game's shared buffer draws whenever the render type changes, which a nametag does several times. Here each type
 * gathers every nametag and draws once: what shows through walls, then what doesn't; in each, backgrounds
 * first, so text lands on them, then the rest in the order first used. A type the game sorts draws far to near, as in
 * the game's own buffer; the rest in the order given.
 ^/
public final class LateOverlays {
    private static final List<Consumer<MultiBufferSource>> pending = new ArrayList<>();
    private static final List<RenderType> BACKGROUNDS = List.of(RenderType.textBackground(), RenderType.textBackgroundSeeThrough());
    // Each type's memory, kept between frames.
    private static final Map<RenderType, ByteBufferBuilder> memory = new HashMap<>();
    private static final Map<RenderType, Boolean> seeThrough = new HashMap<>();
    private static final Map<RenderType, BufferBuilder> started = new LinkedHashMap<>();
    private static boolean inLevel;

    public static void register() {
        toomanyagents.Contained.listen(RenderLevelStageEvent.class, LateOverlays::stage);
        // A level that never reached its block entities, as another mod's rendering may, leaves nothing for the next frame.
        toomanyagents.Contained.listen(RenderFrameEvent.Pre.class, event -> { inLevel = false; pending.clear(); });
    }

    /^* Defers the drawing while the level renders; anywhere else, such as an entity in a GUI, draws now. ^/
    static void draw(MultiBufferSource buffers, Consumer<MultiBufferSource> draw) {
        if (inLevel) pending.add(draw);
        else draw.accept(buffers);
    }

    private static void stage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) inLevel = true;
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) return;
        inLevel = false;
        // Whatever the level left in the shared buffer draws first, as it would have had these drawn into it.
        Minecraft.getInstance().renderBuffers().bufferSource().endLastBatch();
        for (var draw : pending) draw.accept(LateOverlays::buffer);
        pending.clear();
        // What shows through walls first, so a nearer nametag covers a farther one's dim label.
        for (boolean seeThrough : new boolean[] {true, false}) {
            for (var type : List.copyOf(started.keySet())) if (BACKGROUNDS.contains(type) && seeThrough(type) == seeThrough) end(type);
            for (var type : List.copyOf(started.keySet())) if (seeThrough(type) == seeThrough) end(type);
        }
    }

    private static VertexConsumer buffer(RenderType type) {
        return started.computeIfAbsent(type, key -> new BufferBuilder(memory.computeIfAbsent(key, k -> new ByteBufferBuilder(k.bufferSize())), key.mode(), key.format()));
    }

    // The game names these types text_see_through, text_background_see_through and so on.
    private static boolean seeThrough(RenderType type) { return seeThrough.computeIfAbsent(type, key -> key.toString().contains("see_through")); }

    private static void end(RenderType type) {
        var mesh = started.remove(type).build();
        if (mesh == null) return;
        // Far to near, as the game's own buffer draws these types.
        if (type.sortOnUpload()) mesh.sortQuads(memory.get(type), RenderSystem.getVertexSorting());
        type.draw(mesh);
    }

    private LateOverlays() {}
}
*///?}
