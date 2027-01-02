package toomanyagents.ui;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
//? if >=26.4 {
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
//?} else
//import net.minecraft.client.renderer.texture.DynamicTexture;

/** Textures the mod makes itself, each under a new id until release(id). Render thread only. */
public final class Textures {
    private Textures() {}

    /** Makes the image the texture id. Takes the image. */
    public static void register(Identifier id, NativeImage image) {
        //? if >=26.4 {
        try (image) {
            Minecraft.getInstance().getTextureManager().registerProvider(id, new ExternalTextureProvider(TextureResources.from2dImage(id::toString, image)));
        }
        //?} else if >=1.21.5 {
        /*Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(id::toString, image));
        *///?} else
        //Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(image));
    }

    /** Frees a texture register made. */
    public static void release(Identifier id) {
        var textures = Minecraft.getInstance().getTextureManager();
        //? if >=26.4 {
        // The manager forgets what register made without closing it.
        var texture = textures.getTexture(id);
        textures.release(id);
        if (texture instanceof TextureResources resources) resources.close();
        //?} else
        //textures.release(id);
    }
}
