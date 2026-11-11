package toomanyagents;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.bus.api.Event;
import net.neoforged.neoforge.common.NeoForge;

/** A block or section of light changed, as Minecraft would tell clients watching that chunk. One of block or light is set. */
public final class ScriptChunkChangeEvent extends Event {
    /** Whether any script is running; what only scripts observe (changes, particles, entity signals) is posted only then. */
    public static volatile boolean watched;
    public final ServerLevel level;
    public final BlockPos block;
    public final SectionPos light;

    public ScriptChunkChangeEvent(ServerLevel level, BlockPos block, SectionPos light) {
        this.level = level;
        this.block = block;
        this.light = light;
    }

    private record Light(ServerLevel level, SectionPos section) {}
    // Light changes the light engine reported, from any thread, until the server's next tick posts them, each section once.
    private static final java.util.Queue<Light> lightChanges = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** Any thread: a section's light changed while a script runs. */
    public static void lightChanged(ServerLevel level, SectionPos section) { lightChanges.add(new Light(level, section)); }

    /** The server stopped: no script runs and its light changes go nowhere. */
    static void stopped() { watched = false; lightChanges.clear(); }

    /** Server thread, every tick: posts the light changes reported since the last, in order; a stopped server's are dropped. */
    static void drainLight(net.minecraft.server.MinecraftServer server) {
        var posted = new java.util.HashSet<Light>();
        for (Light next; (next = lightChanges.poll()) != null; )
            if (next.level.getServer() == server && posted.add(next)) NeoForge.EVENT_BUS.post(new ScriptChunkChangeEvent(next.level, null, next.section));
    }
}
