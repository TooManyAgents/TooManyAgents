package toomanyagents;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.Event;

/** A block or section of light changed, as Minecraft would tell clients watching that chunk. One of block or light is set. */
public final class ScriptChunkChangeEvent extends Event {
    /** Whether any script is running; light changes are only forwarded then. */
    public static volatile boolean watched;
    public final ServerLevel level;
    public final BlockPos block;
    public final SectionPos light;

    public ScriptChunkChangeEvent(ServerLevel level, BlockPos block, SectionPos light) {
        this.level = level;
        this.block = block;
        this.light = light;
    }
}
