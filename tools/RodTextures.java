import java.awt.image.BufferedImage;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Splits the summoning rod's per-variant art into layers the item model toggles by tint.
 * Usage: java tools/RodTextures.java <dir with summoning_rod_<provider>_{unset,light_blue}[_in_hand].png>
 * The input needs every provider in its unset and light_blue variants; light_blue's cloth becomes a gray layer tinted by dye.
 */
public class RodTextures {
    static final String[] PROVIDERS = {"none", "claude", "openai", "cursor", "grok", "hermes", "pi", "opencode", "omp"};
    static final File OUT = new File("src/main/resources/assets/too_many_agents/textures/item/summoning_rod");

    public static void main(String[] args) throws Exception {
        new File(OUT, "no_provider").mkdirs();
        split(new File(args[0]), "");
        var held = split(new File(args[0]), "_in_hand");
        // Without a mark, the icon crops further down the shaft so the fork fills the slot.
        for (String name : new String[]{"rod", "bare", "knot", "cloth", "head_none"})
            ImageIO.write(held.get(name).getSubimage(9, 7, 16, 16), "png", new File(OUT, "no_provider/" + name.replace("head_none", "head") + ".png"));
    }

    static Map<String, BufferedImage> split(File in, String size) throws Exception {
        var unset = new BufferedImage[PROVIDERS.length];
        var banded = new BufferedImage[PROVIDERS.length];
        for (int p = 0; p < PROVIDERS.length; p++) {
            unset[p] = ImageIO.read(new File(in, "summoning_rod_" + PROVIDERS[p] + "_unset" + size + ".png"));
            banded[p] = ImageIO.read(new File(in, "summoning_rod_" + PROVIDERS[p] + "_light_blue" + size + ".png"));
        }
        int w = unset[0].getWidth(), h = unset[0].getHeight();
        var layers = new LinkedHashMap<String, BufferedImage>();
        for (String name : new String[]{"rod", "bare", "knot", "cloth"}) layers.put(name, new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB));
        for (String provider : PROVIDERS) layers.put("head_" + provider, new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB));
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            boolean byProvider = false, byBand = false;
            for (int p = 0; p < PROVIDERS.length; p++) {
                byBand |= argb(unset[p], x, y) != argb(banded[p], x, y);
                byProvider |= argb(unset[p], x, y) != argb(unset[0], x, y) || argb(banded[p], x, y) != argb(banded[0], x, y);
            }
            if (byProvider && byBand) throw new IllegalStateException("Pixel " + x + "," + y + size + " depends on both provider and band.");
            if (byProvider) {
                for (int p = 0; p < PROVIDERS.length; p++) layers.get("head_" + PROVIDERS[p]).setRGB(x, y, argb(unset[p], x, y));
            } else if (byBand) {
                layers.get("bare").setRGB(x, y, argb(unset[0], x, y));
                int knot = argb(banded[0], x, y);
                layers.get(cloth(knot) ? "cloth" : "knot").setRGB(x, y, cloth(knot) ? gray(knot) : knot);
            } else {
                layers.get("rod").setRGB(x, y, argb(unset[0], x, y));
            }
        }
        for (Map.Entry<String, BufferedImage> layer : layers.entrySet())
            ImageIO.write(layer.getValue(), "png", new File(OUT, layer.getKey() + size + ".png"));
        return layers;
    }

    static int argb(BufferedImage image, int x, int y) {
        int color = image.getRGB(x, y);
        return color >>> 24 == 0 ? 0 : color;
    }

    /** Light blue wool, as opposed to the wood and provider marks. */
    static boolean cloth(int color) {
        return color >>> 24 != 0 && (color & 0xFF) > ((color >> 16) & 0xFF) + 64;
    }

    /** Brightness relative to the lightest cloth shade, so a dye tint reads like vanilla wool. */
    static int gray(int color) {
        int value = Math.min(255, Math.round(255 * luma(color) / luma(0x4EC5E7)));
        return 0xFF000000 | value << 16 | value << 8 | value;
    }

    static float luma(int color) {
        return 0.2126F * ((color >> 16) & 0xFF) + 0.7152F * ((color >> 8) & 0xFF) + 0.0722F * (color & 0xFF);
    }
}
