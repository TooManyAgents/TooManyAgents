plugins {
    id("dev.kikugie.stonecutter")
}

// The target src/ is currently written for. Switch with tools/build "Set active project to 1.21.1",
// and back with tools/build "Reset active project" before committing.
stonecutter active "26.4"

stonecutter parameters {
    // Applies the ["version"] sections of stonecutter.properties.toml.
    properties { tags(current.project) }

    // Names Minecraft or NeoForge changed one for one, so sources carry no condition for them. Each applies from the
    // version that changed it, in Java sources only. Sources use the 26.4 names and older targets get the old ones back.
    replacements {
        // A whole word, which also covers the class names in mixin descriptors.
        fun renamed(since: String, old: String, new: String) = regex(current.parsed >= since) {
            replace("\\b$old\\b", new, "\\b$new\\b", old)
            include("**/*.java")
        }
        // A class or package in new's place while applies, else in old's, dotted in code and slashed in mixin descriptors.
        fun placed(applies: Boolean, old: String, new: String) = regex(applies) {
            fun pattern(name: String) = name.split('.').let { it[0] + "([./])" + it.drop(1).joinToString("\\1") } + "(?!\\w)"
            fun value(name: String) = name.split('.').let { it[0] + "$1" + it.drop(1).joinToString("$1") }
            replace(pattern(old), value(new), pattern(new), value(old))
            include("**/*.java")
        }
        fun moved(since: String, old: String, new: String) = placed(current.parsed >= since, old, new)
        // A method, matched with its opening parenthesis.
        fun method(since: String, old: String, new: String) = regex(current.parsed >= since) {
            replace("\\b$old\\(", "$new(", "\\b$new\\(", "$old(")
            include("**/*.java")
        }
        // A pattern and its replacement each way, for names too common to match alone.
        fun swap(since: String, old: String, oldValue: String, new: String, newValue: String) = regex(current.parsed >= since) {
            replace(old, newValue, new, oldValue)
            include("**/*.java")
        }
        // A GuiGraphics draw call, on the g or graphics every draw goes through.
        fun draw(since: String, old: String, new: String) =
            swap(since, "\\b(g|graphics)\\.$old\\(", "$1.$old(", "\\b(g|graphics)\\.$new\\(", "$1.$new(")
        // The Minecraft instance, by the names the mod gives it.
        val minecraft = "\\b(client|mc|minecraft|Minecraft\\.getInstance\\(\\))"

        renamed("1.21.2", "DimensionTransition", "TeleportTransition")
        renamed("1.21.2", "RelativeMovement", "Relative")
        renamed("1.21.2", "UseAnim", "ItemUseAnimation")
        method("1.21.2", "getMinBuildHeight", "getMinY")
        method("1.21.2", "getMinSection", "getMinSectionY")
        method("1.21.2", "getNormal", "getUnitVec3i")
        method("1.21.2", "getTimer", "getDeltaTracker")
        swap("1.21.2", "$minecraft\\.tell\\(", "$1.tell(", "$minecraft\\.schedule\\(", "$1.schedule(")
        // Entity's, every overload; a path navigation's moveTo keeps its name.
        swap("1.21.5", "\\b(?<!avigation\\(\\)\\.|avigation\\.)moveTo\\(", "moveTo(", "\\bsnapTo\\(", "snapTo(")
        method("1.21.5", "setPixelRGBA", "setPixelABGR")
        method("1.21.5", "isDay", "isBrightOutside")
        swap("1.21.5", "\\bMobEffects\\.DAMAGE_RESISTANCE\\b", "MobEffects.DAMAGE_RESISTANCE", "\\bMobEffects\\.RESISTANCE\\b", "MobEffects.RESISTANCE")
        swap("1.21.6", "\\b(g|graphics)\\.pose\\(\\)\\.pushPose\\(", "$1.pose().pushPose(", "\\b(g|graphics)\\.pose\\(\\)\\.pushMatrix\\(", "$1.pose().pushMatrix(")
        swap("1.21.6", "\\b(g|graphics)\\.pose\\(\\)\\.popPose\\(", "$1.pose().popPose(", "\\b(g|graphics)\\.pose\\(\\)\\.popMatrix\\(", "$1.pose().popMatrix(")
        draw("1.21.6", "renderTooltip", "setTooltipForNextFrame")
        method("1.21.11", "canInteractWithBlock", "isWithinBlockInteractionRange")
        method("1.21.11", "canInteractWithEntity", "isWithinEntityInteractionRange")
        renamed("1.21.11", "ResourceLocation", "Identifier")
        // ResourceKey's; a TagKey, a texture atlas and a render type's texture, always named so, keep their location().
        regex(current.parsed >= "1.21.11") {
            replace("(?<!\\b(?:tag|atlas|texture))\\.location\\(\\)", ".identifier()", "\\.identifier\\(\\)", ".location()")
            include("**/*.java")
        }
        moved("1.21.11", "net.minecraft.client.renderer.RenderType", "net.minecraft.client.renderer.rendertype.RenderType")
        moved("1.21.11", "net.minecraft.Util", "net.minecraft.util.Util")
        moved("1.21.11", "net.minecraft.client.model.IllagerModel", "net.minecraft.client.model.monster.illager.IllagerModel")
        moved("1.21.11", "net.minecraft.world.level.GameRules", "net.minecraft.world.level.gamerules.GameRules")
        moved("1.21.11", "net.minecraft.world.entity.animal.horse", "net.minecraft.world.entity.animal.equine")
        for ((old, new) in listOf("Bee" to "bee", "Cat" to "feline", "Chicken" to "chicken", "Fox" to "fox", "IronGolem" to "golem", "Panda" to "panda",
            "Parrot" to "parrot", "Pig" to "pig", "Rabbit" to "rabbit"))
            moved("1.21.11", "net.minecraft.world.entity.animal.$old", "net.minecraft.world.entity.animal.$new.$old")
        moved("1.21.11", "net.minecraft.world.entity.monster.Spider", "net.minecraft.world.entity.monster.spider.Spider")
        moved("1.21.11", "net.minecraft.world.entity.monster.AbstractIllager", "net.minecraft.world.entity.monster.illager.AbstractIllager")
        moved("1.21.11", "net.minecraft.world.entity.monster.ZombieVillager", "net.minecraft.world.entity.monster.zombie.ZombieVillager")
        moved("1.21.11", "net.minecraft.world.entity.npc.Villager", "net.minecraft.world.entity.npc.villager.Villager")
        moved("1.21.11", "net.minecraft.world.entity.projectile.AbstractArrow", "net.minecraft.world.entity.projectile.arrow.AbstractArrow")
        moved("1.21.11", "net.minecraft.world.entity.projectile.ThrownEnderpearl",
            "net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl")
        moved("1.21.11", "net.minecraft.world.entity.vehicle.AbstractMinecart", "net.minecraft.world.entity.vehicle.minecart.AbstractMinecart")
        moved("1.21.11", "net.minecraft.world.entity.vehicle.Boat", "net.minecraft.world.entity.vehicle.boat.Boat")
        renamed("26.1", "GuiGraphics", "GuiGraphicsExtractor")
        renamed("26.1", "ClickType", "ContainerInput")
        renamed("26.1", "EndDragonFight", "EnderDragonFight")
        draw("26.1", "drawString", "text")
        draw("26.1", "drawCenteredString", "centeredText")
        draw("26.1", "drawWordWrap", "textWithWordWrap")
        draw("26.1", "renderOutline", "outline")
        draw("26.1", "renderItem", "item")
        draw("26.1", "renderFakeItem", "fakeItem")
        draw("26.1", "renderItemDecorations", "itemDecorations")
        method("26.1", "renderBackground", "extractBackground")
        method("26.1", "renderTransparentBackground", "extractTransparentBackground")
        renamed("26.1", "DANGER_POWDER_SNOW", "ON_TOP_OF_POWDER_SNOW")
        renamed("26.1", "DANGER_FIRE", "FIRE_IN_NEIGHBOR")
        renamed("26.1", "DANGER_OTHER", "DAMAGING_IN_NEIGHBOR")
        // A system message, called straight on getChat(); the four-argument addMessage keeps its name. Only the method
        // is matched, as the getChat() swap below matches the call before it.
        swap("26.1", "(?<=getChat\\(\\))\\.addMessage\\(", ".addMessage(", "\\.addClientSystemMessage\\(", ".addClientSystemMessage(")
        swap("26.1", "\\bChunkPos\\.asLong\\(", "ChunkPos.asLong(", "\\bChunkPos\\.pack\\(", "ChunkPos.pack(")
        moved("26.1", "net.minecraft.client.GuiMessage", "net.minecraft.client.multiplayer.chat.GuiMessage")
        moved("26.1", "net.minecraft.client.GuiMessageTag", "net.minecraft.client.multiplayer.chat.GuiMessageTag")
        moved("26.1", "net.minecraft.client.renderer.block.model.BakedQuad", "net.minecraft.client.resources.model.geometry.BakedQuad")
        swap("26.1", "\\bLevelResource\\.(\\w+)\\.getId\\(\\)", "LevelResource.$1.getId()", "\\bLevelResource\\.(\\w+)\\.id\\(\\)", "LevelResource.$1.id()")
        swap("26.2", "$minecraft\\.screen\\b", "$1.screen", "$minecraft\\.gui\\.screen\\(\\)", "$1.gui.screen()")
        swap("26.2", "$minecraft\\.setScreen\\(", "$1.setScreen(", "$minecraft\\.gui\\.setScreen\\(", "$1.gui.setScreen(")
        swap("26.2", "\\.gui\\.getChat\\(\\)", ".gui.getChat()", "\\.gui\\.hud\\.getChat\\(\\)", ".gui.hud.getChat()")
        swap("26.2", "$minecraft\\.getOverlay\\(\\)", "$1.getOverlay()", "$minecraft\\.gui\\.overlay\\(\\)", "$1.gui.overlay()")
        moved("26.2", "net.minecraft.world.entity.monster.Slime", "net.minecraft.world.entity.monster.cubemob.Slime")
        // The entity type constants; EntityType.Builder stays.
        swap("26.2", "\\bEntityType\\.([A-Z][A-Z_]+)\\b", "EntityType.$1", "\\bEntityTypes\\.([A-Z][A-Z_]+)\\b", "EntityTypes.$1")
        // Reads only: 26.2 hides the GUI with a toggle, not by setting the field.
        swap("26.2", "$minecraft\\.options\\.hideGui\\b(?!\\s*=[^=])", "$1.options.hideGui", "$minecraft\\.gui\\.hud\\.isHidden\\(\\)", "$1.gui.hud.isHidden()")
        renamed("26.3", "EnderMan", "Enderman")
        renamed("26.4", "STICKY_HONEY", "STICKY")
        renamed("26.3", "RedStoneWireBlock", "RedstoneWireBlock")
        renamed("26.3", "invulnerableTime", "damageCooldownTime")
        swap("26.3", "\\bInputConstants\\.Type\\.KEYSYM\\b", "InputConstants.Type.KEYSYM", "\\bInputConstants\\.Type\\.KEYBOARD\\b", "InputConstants.Type.KEYBOARD")
        swap("26.3", "\\.getWindow\\(\\)\\.getWindow\\(\\)", ".getWindow().getWindow()", "\\.getWindow\\(\\)\\.handle\\(\\)", ".getWindow().handle()")
        // Opening a URI or Path in the system's browser or file manager. Util is matched in either package, whichever
        // replacement runs first.
        swap("26.3", "\\bnet\\.minecraft\\.(?:util\\.)?Util\\.getPlatform\\(\\)\\.open(Uri|Path)\\(", "net.minecraft.Util.getPlatform().open$1(",
            "\\bcom\\.mojang\\.blaze3d\\.Blaze3D\\.open(Uri|Path)\\(", "com.mojang.blaze3d.Blaze3D.open$1(")
        swap("26.3", "\\bnet\\.minecraft\\.client\\.Minecraft\\.ON_OSX\\b", "net.minecraft.client.Minecraft.ON_OSX",
            "\\bnet\\.minecraft\\.client\\.input\\.InputQuirks\\.ON_OSX\\b", "net.minecraft.client.input.InputQuirks.ON_OSX")
        method("26.3", "setInvulnerable", "setPermanentlyInvulnerable")
        method("26.3", "getGuiLeft", "getLeftPos")
        method("26.3", "getGuiTop", "getTopPos")
        method("26.3", "getNewDamage", "getHealthDamage")
        swap("26.3", "\\bPushReaction\\.BLOCK\\b", "PushReaction.BLOCK", "\\bPushReaction\\.IMMOVEABLE\\b", "PushReaction.IMMOVEABLE")
        swap("26.3", "\\bFMLEnvironment\\.dist\\b", "FMLEnvironment.dist", "\\bFMLEnvironment\\.getDist\\(\\)", "FMLEnvironment.getDist()")
        moved("26.3", "com.mojang.blaze3d.platform.GlStateManager", "com.mojang.renderpearl.backend.opengl.GlStateManager")
        moved("26.3", "com.mojang.blaze3d.vertex.VertexFormat", "com.mojang.renderpearl.api.vertex.VertexFormat")
        moved("26.3", "net.neoforged.neoforge.client.model.data.ModelData", "net.neoforged.neoforge.model.data.ModelData")
        moved("26.3", "net.neoforged.neoforge.common.util.TriState", "net.minecraft.util.TriState")
        moved("26.3", "net.minecraft.world.entity.npc.VillagerProfession", "net.minecraft.world.entity.npc.villager.VillagerProfession")
        moved("26.3", "net.minecraft.world.entity.animal.Sheep", "net.minecraft.world.entity.animal.sheep.Sheep")
        renamed("26.4", "RegisterGuiLayersEvent", "RegisterHudLayersEvent")
        renamed("26.4", "VanillaGuiLayers", "VanillaHudLayers")
        renamed("26.4", "RenderGuiEvent", "RenderHudEvent")
        renamed("26.4", "RenderGuiLayerEvent", "RenderHudLayerEvent")
        // A block's sounds, now a registry entry named by its key.
        moved("26.4", "net.minecraft.world.level.block.SoundType", "net.minecraft.world.level.block.sounds.BlockSoundSets")
        swap("26.4", "\\bSoundType\\.(?=[A-Z])", "SoundType.", "\\bBlockSoundSets\\.(?=[A-Z])", "BlockSoundSets.")
        method("26.4", "isHurt", "canHealNaturally")
        method("26.4", "isHoveredOrFocused", "isHighlighted")
        renamed("26.4", "PlaceOnWaterBlockItem", "PlaceOnFluidBlockItem")
        renamed("26.4", "EquipmentDispenseItemBehavior", "EquipDispenseBehavior")
        moved("26.4", "net.minecraft.client.renderer.RenderPipelines", "net.minecraft.client.renderer.pipeline.RenderPipelines")
        // In renderpearl only from 26.3 until 26.4 moved it back.
        placed(current.parsed < "26.3" || current.parsed >= "26.4", "com.mojang.renderpearl.api.pipeline.RenderPipeline",
            "com.mojang.blaze3d.pipeline.RenderPipeline")
        // A block's sound, now one of its sound set's.
        for ((set, kind) in listOf("COPPER" to "break", "COPPER" to "hit", "COPPER" to "place", "AMETHYST_BLOCK" to "hit",
            "AMETHYST_CLUSTER" to "break"))
            swap("26.4", "\\bSoundEvents\\.${set}_${kind.uppercase()}\\b", "SoundEvents.${set}_${kind.uppercase()}",
                "\\bSoundEvents\\.$set\\.${kind}Sound\\(\\)\\.orElseThrow\\(\\)\\.value\\(\\)", "SoundEvents.$set.${kind}Sound().orElseThrow().value()")
        // NeoForge's common tags that name both a block and an item tag.
        swap("26.4", "\\bTags\\.Blocks\\.(ORES|GRAVELS|SANDSTONE_BLOCKS|END_STONES)\\b", "Tags.Blocks.$1",
            "\\bTags\\.BlockItems\\.(ORES|GRAVELS|SANDSTONE_BLOCKS|END_STONES)\\.block\\(\\)", "Tags.BlockItems.$1.block()")
    }
}

// The agent runtime's pins and the bundled plugin are the same for every Minecraft version, so the root project builds
// them once into build/ and every target's JAR packs that one output.

// The JAR carries only the runtime's pins and our supervisor; the game installs Node.js and BB from them.
val bbRuntimePins = files("bb-runtime/package.json", "bb-runtime/package-lock.json", "bb-runtime/platforms.json",
    "bb-runtime/supervisor.ts", "tools/bbruntime.py")
val packageBbRuntime = tasks.register<Exec>("packageBbRuntime") {
    inputs.files(bbRuntimePins)
    outputs.dir(layout.buildDirectory.dir("bb-runtime-jar"))
    commandLine("python3", "tools/bbruntime.py")
}

tasks.register<Exec>("packageBbPlugin") {
    // The plugin is built with the pinned BB's own CLI, which this assembles for the build's computer.
    mustRunAfter(packageBbRuntime)
    inputs.files(fileTree("bb-plugin") { exclude("node_modules/**", "dist/**") }, file("tools/package-plugin"), bbRuntimePins)
    outputs.file(layout.buildDirectory.file("bb-plugin.zip"))
    outputs.file(file("bb-plugin/dist/server.js"))
    outputs.file(file("bb-plugin/dist/scripting/bot.js"))
    outputs.file(file("bb-plugin/dist/scripting/licenses.txt"))
    outputs.dir(layout.buildDirectory.dir("generated/files-view"))
    outputs.file(file("bb-plugin/node_modules/.package-lock.json"))
    commandLine("python3", "tools/package-plugin")
}
