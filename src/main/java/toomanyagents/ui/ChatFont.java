package toomanyagents.ui;

import com.mojang.blaze3d.font.GlyphProvider;
import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.FontOption;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.providers.TrueTypeGlyphProviderDefinition;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * What the chat draws its text with: Minecraft's font, or Inter and JetBrains Mono when the modern chat font is on.
 * Minecraft rasterizes a TrueType font at one resolution, so the fonts load for the scale the chat draws at, only
 * while it is in use.
 */
final class ChatFont {
    private static final int SCALES = 10, HEADINGS = 2;
    // Inter's letters sit a little tighter than designed, standing in for the kerning Minecraft can't apply. In units of the 9-unit line.
    private static final float TRACKING = 0.1F;
    // A touch over Minecraft's 7-unit capitals; Inter at the 9-unit line height draws noticeably smaller than Minecraft's font.
    private static final float SIZE = 10F;
    private static final ResourceLocation CODE = id("code"), CODE_BOLD = id("code_bold"), BOLD = id("inter_bold");
    private static final Font[] fonts = new Font[SCALES + 1];
    private static final Loaded[] loaded = new Loaded[SCALES + 1];

    private ChatFont() {}

    /** The chat's font for text drawn at this many screen pixels per unit. Headings keep the next sizes up loaded too. */
    static Font get(int scale) {
        int s = Math.clamp(scale, 1, SCALES);
        for (int other = 1; other <= SCALES; other++) if (other < s || other > s + HEADINGS || !enabled()) release(other);
        if (!enabled()) return Minecraft.getInstance().font;
        // Glyphs resolve through this lookup on every draw, so a released or reloaded scale just loads again.
        if (fonts[s] == null) fonts[s] = new Font(font -> fontSet(s, font), false);
        return fonts[s];
    }

    /** Loads the fonts the chat draws at this scale, its headings' too, so the first chat opened doesn't wait for them. */
    static void warm(int scale) {
        if (!enabled()) return;
        get(scale).width("a");
        for (int steps = 1; steps <= HEADINGS; steps++) larger(scale, steps).width("a");
    }

    /** The font for text drawn steps pixels per unit larger than the chat's, scaled up to it. */
    static Font larger(int scale, int steps) {
        int s = Math.clamp(scale + steps, 1, SCALES);
        if (!enabled()) return Minecraft.getInstance().font;
        if (fonts[s] == null) fonts[s] = new Font(font -> fontSet(s, font), false);
        return fonts[s];
    }

    /** Minecraft fakes bold by drawing twice a pixel apart, which smears Inter; it has a real bold. */
    static Style bold(Font font, Style style) { return modern(font) ? style.withFont(BOLD) : style.withBold(true); }

    /** Inline code in bold text, such as a heading, stays bold. */
    static Style code(Style style) { return style.withFont(BOLD.equals(style.getFont()) ? CODE_BOLD : CODE); }

    /** Minecraft's hard one-pixel shadow suits its pixel font but blurs Inter. */
    static boolean shadow(Font font) { return !modern(font); }

    private static boolean enabled() { return TooManyAgentsClientSettings.get().modernChatFont(); }

    private static boolean modern(Font font) {
        for (var each : fonts) if (each != null && each == font) return true;
        return false;
    }

    private static FontSet fontSet(int s, ResourceLocation font) {
        var minecraft = Minecraft.getInstance();
        var fallback = minecraft.font.getFontSet(Style.DEFAULT_FONT);
        // A resource reload replaces Minecraft's fonts, whose glyphs ours fall back to.
        if (loaded[s] != null && loaded[s].fallback != fallback) release(s);
        if (loaded[s] == null) loaded[s] = new Loaded(s, fallback);
        return font.equals(Style.DEFAULT_FONT) ? loaded[s].text : font.equals(BOLD) ? loaded[s].bold
            : font.equals(CODE) ? loaded[s].code : font.equals(CODE_BOLD) ? loaded[s].codeBold : minecraft.font.getFontSet(font);
    }

    private static void release(int s) {
        if (loaded[s] == null) return;
        loaded[s].close();
        loaded[s] = null;
    }

    /** Inter and JetBrains Mono, each in medium and bold, at one scale, each falling back to Minecraft's own glyphs. */
    private static final class Loaded {
        final FontSet fallback, text, bold, code, codeBold;
        private final List<GlyphProvider> providers = new ArrayList<>();
        private final List<FontSet> sets = new ArrayList<>();

        Loaded(int scale, FontSet fallback) {
            this.fallback = fallback;
            text = load("inter_medium", scale);
            bold = load("inter_bold", scale);
            code = load("jetbrains_mono_medium", scale);
            codeBold = load("jetbrains_mono_bold", scale);
        }

        private FontSet load(String name, int scale) {
            var minecraft = Minecraft.getInstance();
            var all = new ArrayList<GlyphProvider.Conditional>();
            try {
                var provider = new TrueTypeGlyphProviderDefinition(id(name + ".ttf"), SIZE, scale, TrueTypeGlyphProviderDefinition.Shift.NONE, "")
                    .unpack().left().orElseThrow().load(minecraft.getResourceManager());
                providers.add(provider);
                all.add(new GlyphProvider.Conditional(name.startsWith("inter") ? new InterGlyphs((TrueTypeGlyphProvider) provider, scale, TRACKING) : provider, FontOption.Filter.ALWAYS_PASS));
            } catch (Exception failure) {
                // Without the file the chat keeps Minecraft's glyphs.
                com.mojang.logging.LogUtils.getLogger().warn("Could not load the {} chat font", name, failure);
            }
            all.addAll(fallback.allProviders);
            var set = new FontSet(minecraft.getTextureManager(), id(name + "_" + scale));
            set.reload(all, options());
            sets.add(set);
            return set;
        }

        void close() {
            sets.forEach(FontSet::close);
            providers.forEach(GlyphProvider::close);
        }
    }

    /** The glyph variants Minecraft's own fonts use, from its language options. */
    private static EnumSet<FontOption> options() {
        var options = Minecraft.getInstance().options;
        var result = EnumSet.noneOf(FontOption.class);
        if (options.forceUnicodeFont().get()) result.add(FontOption.UNIFORM);
        if (options.japaneseGlyphVariants().get()) result.add(FontOption.JAPANESE_VARIANTS);
        return result;
    }

    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("too_many_agents", path); }
}
