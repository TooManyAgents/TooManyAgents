package toomanyagents.screens;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;
import toomanyagents.LocalState;
import toomanyagents.ui.HudHint;

/**
 * The hints a screen shows until the player has done each thing once. What they've learned is kept on this computer,
 * for every world. Render thread only.
 */
final class ScreenTips {
    enum Tip {
        USE("Click to use the page"),
        OPEN("Sneak and right-click to open"),
        BREAK("Sneak and hold left-click to break"),
        STOP_TYPING("Typing on the screen, press Esc to stop"),
        ERASE("Drawing, right-click to erase");

        final String text;
        Tip(String text) { this.text = text; }
    }

    private static Set<Tip> learned;

    private ScreenTips() {}

    /** Shows the tips not learned yet, the first nearest the hotbar. */
    static void show(Tip... tips) {
        for (var tip : tips) if (!learned().contains(tip)) HudHint.add(HudHint.INTERACTION, tip.text);
    }

    /** Opening or breaking a screen teaches both, since they're the two sneak actions. */
    static void learn(Tip tip) {
        var tips = tip == Tip.OPEN || tip == Tip.BREAK ? EnumSet.of(Tip.OPEN, Tip.BREAK) : EnumSet.of(tip);
        if (!learned().addAll(tips)) return;
        var names = new JsonArray();
        learned.forEach(t -> names.add(t.name().toLowerCase()));
        var data = new JsonObject();
        data.add("learned", names);
        LocalState.writeLater(file(), data);
    }

    private static Set<Tip> learned() {
        if (learned != null) return learned;
        learned = EnumSet.noneOf(Tip.class);
        var data = LocalState.read(file());
        if (data.has("learned")) try {
            for (var name : data.getAsJsonArray("learned"))
                for (var tip : Tip.values()) if (tip.name().equalsIgnoreCase(name.getAsString())) learned.add(tip);
        } catch (RuntimeException wrongShape) {
            LocalState.setAside(file(), wrongShape);
            learned.clear();
        }
        return learned;
    }

    private static Path file() { return LocalState.root().resolve("screen-tips.json"); }
}
