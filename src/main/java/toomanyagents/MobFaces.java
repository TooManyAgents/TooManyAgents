package toomanyagents;

import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.chat.Component;
//? if >=1.21.9
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;

/**
 * Each mob's 8x8 face, as a glyph in the faces font for chat. The font is the list of
 * faces, read once from the mod's own assets so the server knows it too.
 */
public final class MobFaces {
    //? if >=1.21.9 {
    private static final FontDescription FONT = new FontDescription.Resource(Identifier.fromNamespaceAndPath("too_many_agents", "faces"));
    //?} else
    //private static final Identifier FONT = Identifier.fromNamespaceAndPath("too_many_agents", "faces");
    private static final String PREFIX = "too_many_agents:gui/mob_face/", PAD = "";
    private static final Map<String, String> GLYPHS = load();
    private static final List<String> COATS = List.of("variant", "Variant", "Type", "RabbitType", "Color");

    private MobFaces() {}

    /**
     * The face as a glyph, to go before a speaker's name in chat; a plain square for a mob without one of its own.
     * Variants, as Variants.of writes them, pick the face of a mob with one for each; one without its own gets the mob's.
     */
    public static MutableComponent glyph(String mob, String variants) {
        if (mob.isBlank()) return Component.empty();
        String name = name(mob), glyph = GLYPHS.get(name + "/" + coat(variants));
        if (glyph == null) glyph = GLYPHS.getOrDefault(name, GLYPHS.get("unknown"));
        // White and upright, whatever the name around it is.
        return Component.literal(glyph).withStyle(style -> style.withFont(FONT).withColor(0xFFFFFF).withItalic(false));
    }

    /** The line with any faces taken out, for a player who doesn't want them. */
    public static Component withoutFaces(Component line) {
        var contents = line.getContents();
        if (contents instanceof TranslatableContents translatable)
            contents = new TranslatableContents(translatable.getKey(), translatable.getFallback(),
                Arrays.stream(translatable.getArgs()).map(arg -> arg instanceof Component part ? withoutFaces(part) : arg).toArray());
        else if (FONT.equals(line.getStyle().getFont())) contents = PlainTextContents.EMPTY;
        var copy = MutableComponent.create(contents).setStyle(line.getStyle());
        for (var sibling : line.getSiblings()) copy.append(withoutFaces(sibling));
        return copy;
    }

    /** Faces are drawn for vanilla mobs and our own, so another mod's mob of the same name gets none. */
    private static String name(String mob) {
        var id = Identifier.tryParse(mob);
        if (id == null || !id.getNamespace().equals("minecraft") && !id.getNamespace().equals("too_many_agents")) return "";
        return id.getPath();
    }

    /** What the variant's face is named: its id, or its number for a mob that saves one, such as a rabbit or a sheep's wool. */
    private static String coat(String variants) {
        var saved = Nbt.parse(variants);
        for (String tag : COATS) {
            String id = Nbt.string(saved, tag);
            if (!id.isEmpty()) return id.replace("minecraft:", "");
            // A horse's markings are in the number too, above the coat's eight bits.
            int number = Nbt.integer(saved, tag, -1);
            if (number >= 0) return Integer.toString(number & 0xFF);
        }
        return "";
    }

    private static Map<String, String> load() {
        var glyphs = new HashMap<String, String>();
        try (var stream = MobFaces.class.getResourceAsStream("/assets/too_many_agents/font/faces.json")) {
            for (var provider : JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("providers")) {
                var face = provider.getAsJsonObject();
                if (!face.get("type").getAsString().equals("bitmap")) continue;
                String file = face.get("file").getAsString(), name = file.substring(PREFIX.length(), file.length() - 4);
                // The font trims a face's clear columns on the right; a pixel of space each gives them back, so names line up.
                glyphs.put(name, face.getAsJsonArray("chars").get(0).getAsString() + PAD.repeat(8 - width(name)));
            }
        } catch (Exception failure) {
            com.mojang.logging.LogUtils.getLogger().warn("Could not read the faces font", failure);
        }
        return Map.copyOf(glyphs);
    }

    /** Columns up to the face's rightmost visible pixel, as the font measures it. */
    private static int width(String name) throws java.io.IOException {
        try (var stream = MobFaces.class.getResourceAsStream("/assets/too_many_agents/textures/gui/mob_face/" + name + ".png")) {
            var image = javax.imageio.ImageIO.read(stream);
            for (int x = image.getWidth() - 1; x >= 0; x--)
                for (int y = 0; y < image.getHeight(); y++) if (image.getRGB(x, y) >>> 24 != 0) return x + 1;
            return 0;
        }
    }
}
