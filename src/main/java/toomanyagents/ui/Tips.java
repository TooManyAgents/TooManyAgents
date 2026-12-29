package toomanyagents.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import toomanyagents.LocalState;

/**
 * The hints that show until the player has done each thing once. What they've learned is kept on this computer,
 * for every world. Render thread only.
 */
public final class Tips {
    public enum Tip {
        USE("Click to use the page"),
        OPEN("Sneak and right-click to open"),
        BREAK("Sneak and hold left-click to break"),
        STOP_TYPING("Typing on the screen, press Esc to stop"),
        ERASE("Drawing, right-click to erase"),
        // Talking out loud. These name keys and agents, so whoever shows them writes them.
        TALK(""), SPEAK(""), MUTE(""), STOP_TALKING(""),
        // The empty agents pane's offer to import projects, learned by importing some or by declining.
        IMPORT("");

        final String text;
        Tip(String text) { this.text = text; }
    }

    // A tip that counts its showings is given up on after this many.
    private static final int ENOUGH = 5;
    private static Set<Tip> learned;
    private static final Map<Tip, Integer> SEEN = new EnumMap<>(Tip.class);

    private Tips() {}

    /** Shows the tips not learned yet, the first nearest the hotbar. */
    public static void show(Tip... tips) {
        for (var tip : tips) if (!known(tip)) HudHint.add(HudHint.INTERACTION, tip.text);
    }

    public static boolean known(Tip tip) { return learned().contains(tip); }

    /** Opening or breaking a screen teaches both, since they're the two sneak actions. */
    public static void learn(Tip tip) {
        if (learned().addAll(tip == Tip.OPEN || tip == Tip.BREAK ? EnumSet.of(Tip.OPEN, Tip.BREAK) : EnumSet.of(tip))) save();
    }

    /** Counts one showing of a tip not everyone wants to learn. */
    public static void seen(Tip tip) {
        if (known(tip)) return;
        if (SEEN.merge(tip, 1, Integer::sum) >= ENOUGH) learned().add(tip);
        save();
    }

    private static void save() {
        var names = new JsonArray();
        learned.forEach(tip -> names.add(tip.name().toLowerCase()));
        var seen = new JsonObject();
        SEEN.forEach((tip, times) -> seen.addProperty(tip.name().toLowerCase(), times));
        var data = new JsonObject();
        data.add("learned", names);
        data.add("seen", seen);
        LocalState.writeLater(file(), data);
    }

    private static Set<Tip> learned() {
        if (learned != null) return learned;
        learned = EnumSet.noneOf(Tip.class);
        var data = LocalState.read(file());
        try {
            for (var tip : Tip.values()) {
                String name = tip.name().toLowerCase();
                if (data.has("learned") && data.getAsJsonArray("learned").contains(new com.google.gson.JsonPrimitive(name))) learned.add(tip);
                if (data.has("seen") && data.getAsJsonObject("seen").has(name)) SEEN.put(tip, data.getAsJsonObject("seen").get(name).getAsInt());
            }
        } catch (RuntimeException wrongShape) {
            LocalState.setAside(file(), wrongShape);
            learned.clear();
            SEEN.clear();
        }
        return learned;
    }

    private static Path file() { return LocalState.root().resolve("screen-tips.json"); }
}
