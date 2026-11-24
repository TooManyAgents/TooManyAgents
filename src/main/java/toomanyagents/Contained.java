package toomanyagents;

import com.mojang.logging.LogUtils;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

/**
 * Keeps a failure in one of the mod's own listeners from taking the game down with it. The game calls these every
 * tick, frame or input, and anything they throw would otherwise crash the client or close the world. A failure is
 * logged and that listener's work is skipped for the moment.
 */
public final class Contained {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** When each failing line was last logged, so one that fails every tick doesn't flood the log. */
    private static final Map<String, Long> LOGGED = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicInteger FAILURES = new java.util.concurrent.atomic.AtomicInteger();
    private Contained() {}

    /** Registers a game event listener whose failures are logged instead of thrown into the game. */
    public static <E extends Event> void listen(Class<E> event, Consumer<E> listener) {
        listen(EventPriority.NORMAL, false, event, listener);
    }

    public static <E extends Event> void listen(EventPriority priority, boolean receiveCanceled, Class<E> event, Consumer<E> listener) {
        NeoForge.EVENT_BUS.addListener(priority, receiveCanceled, event, received -> run(event.getName(), () -> listener.accept(received)));
    }

    public static void run(String doing, Runnable work) {
        try { work.run(); } catch (Exception | LinkageError | StackOverflowError failure) { report(doing, failure); }
    }

    /** How many failures there have been, for drawing to notice a new one and tidy up after it. */
    public static int failures() { return FAILURES.get(); }

    /** Logs a failure with its stack once a minute for each line that throws it. */
    public static void report(String doing, Throwable failure) {
        FAILURES.incrementAndGet();
        var stack = failure.getStackTrace();
        String line = stack.length == 0 ? failure.toString() : stack[0].toString();
        long now = System.nanoTime();
        Long last = LOGGED.put(line, now);
        if (last == null || now - last > TimeUnit.MINUTES.toNanos(1)) LOGGER.error("Too Many Agents failed in {} and carried on", doing, failure);
        else LOGGED.put(line, last);
    }
}
