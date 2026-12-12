package toomanyagents.ui;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
//? if >=26.4 {
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
//?} else if >=26.3 {
/*import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
*///?} else {
/*import net.minecraft.client.renderer.texture.DynamicTexture;
*///?}

/** Textures the mod makes itself, each under a new id until release(id). Render thread only. */
public final class Textures {
    private Textures() {}

    /** Makes the image the texture id. Takes the image. */
    public static void register(Identifier id, NativeImage image) {
        //? if >=26.4 {
        try (image) { own(id, TextureResources.from2dImage(id::toString, image)); }
        //?} else if >=1.21.5 {
        /*Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(id::toString, image));
        *///?} else
        //Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(image));
    }

    //? if >=26.3 {
    /** Makes a texture rendered on the GPU the texture id. Takes the texture. */
    public static void register(Identifier id, GpuTexture texture) {
        var view = RenderSystem.getDevice().createTextureView(texture);
        //? if >=26.4 {
        // Sampled as the game sampled any texture before 26.4.
        own(id, new TextureResources(texture, view,
            RenderSystem.getSamplerCache().getSampler(AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.NEAREST, FilterMode.LINEAR, false)));
        //?} else
        //Minecraft.getInstance().getTextureManager().register(id, new Rendered(texture, view));
    }
    //?}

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

    //? if >=26.4 {
    private static void own(Identifier id, TextureResources texture) {
        Minecraft.getInstance().getTextureManager().registerProvider(id, new ExternalTextureProvider(texture));
    }
    //?} else if >=26.3 {
    /*private static final class Rendered extends AbstractTexture {
        Rendered(GpuTexture texture, com.mojang.renderpearl.api.textures.GpuTextureView view) {
            this.texture = texture;
            this.textureView = view;
        }
    }
    *///?}
}
