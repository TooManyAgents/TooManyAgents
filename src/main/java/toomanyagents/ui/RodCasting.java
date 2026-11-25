package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import com.mojang.math.Axis;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import org.slf4j.Logger;
import toomanyagents.ProjectColor;
import toomanyagents.stations.Stations;
import toomanyagents.stations.SummoningOrb;
import toomanyagents.stations.SummoningRod;

/**
 * Casting with the summoning rod. Wind it up and release: the project's usual reasoning at first, then holding on
 * charges from the lowest level up, the rod rising and chiming with each. The orb flies like an arrow and places a new
 * agent's ghost where it lands. Hitting an agent twice, with the rod or while holding the agent key, archives it.
 */
public final class RodCasting {
    private static final Logger LOG = LogUtils.getLogger();
    /** A release before the rod is wound up casts nothing, as with a trident. */
    private static final int WIND = 8;
    /** Holding this long lights the first level; a release before then casts the usual one. */
    private static final int GRACE = 28;
    /** Ticks per reasoning level while charging. */
    private static final int STEP = 9;
    /** How long a cast's choices stay under the crosshair. */
    private static final int SHOWN = 14;
    /** The rod rises steadily to START until the first level, then a step per level over RISE, and flicks down over FLICK. */
    private static final float START = 0.3F, RISE = 5, FLICK = 8;
    /** How long a hit agent waits for the second hit that archives it. */
    private static final int ARMED = 40;
    /** A major pentatonic run, in semitones, for the chimes. */
    private static final int[] SCALE = {0, 2, 4, 7, 9, 12, 14, 16, 19, 21};

    private final Supplier<? extends AgentUiAccess> agents;
    private final Function<Entity, String> agentOf;
    private final Map<String, Plan> plans = new HashMap<>();
    /** When each plan may be fetched again: never while one is on its way, and not for a while after one fails. */
    private final Map<String, Long> waiting = new HashMap<>();
    /** The world and BB the plans came from. */
    private List<Object> scope = List.of();
    private int chimed = -1;
    private long chimedAt;
    private long castAt = -100;
    private HumanoidArm castArm = HumanoidArm.RIGHT;
    private Cast cast;
    /** The body waiting for its second hit, outlined until the wait runs out. */
    private static Entity armed;
    private static long armedUntil;
    /** Your own agent under the crosshair while you hold the rod or the agent key, and whether a hit would archive it. */
    private static Entity hovered;
    private static boolean archivable;

    /**
     * What a cast sends, apart from the reasoning level, and the provider and model it shows. levels runs lowest first;
     * usual is the one BB remembers for the project.
     */
    private record Plan(JsonObject choices, String provider, String model, List<String> levels, int usual, long fetched) {}

    /** The last release: what it cast, if it threw, shown briefly, and how high the rod was as it came down. */
    private record Cast(Plan plan, int level, String color, float lift, boolean thrown, boolean charged) {}

    public RodCasting(IEventBus modBus, Supplier<? extends AgentUiAccess> agents, Function<Entity, String> agentOf) {
        this.agents = agents;
        this.agentOf = agentOf;
        modBus.addListener((RegisterGuiLayersEvent event) -> event.registerAbove(VanillaGuiLayers.CROSSHAIR,
            ResourceLocation.fromNamespaceAndPath("too_many_agents", "rod_charge"), (graphics, tick) -> ContainedDraw.run(graphics.pose(), "drawing the rod's charge", () -> renderCharge(graphics, tick))));
        modBus.addListener((RegisterClientExtensionsEvent event) -> event.registerItem(new Hold(), Stations.SUMMONING_ROD.get()));
        modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> event.registerEntityRenderer(Stations.SUMMONING_ORB.get(), SummoningOrbRenderer::new));
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, this::tick);
        toomanyagents.Contained.listen(LivingEntityUseItemEvent.Stop.class, this::release);
        toomanyagents.Contained.listen(AttackEntityEvent.class, this::hit);
        toomanyagents.Contained.listen(InputEvent.InteractionKeyMappingTriggered.class, this::keyHit);
        SummoningOrb.summon = (spawn, pos) -> Minecraft.getInstance().execute(() -> summon(spawn, pos));
    }

    private static String key(SummoningRod.Settings rod) { return rod.providerId() + "|" + rod.projectId(); }

    /** The rod's project, or the default for one without. */
    private String project(SummoningRod.Settings rod) {
        return rod.hasProject() ? rod.projectId() : AgentModels.defaultProject(agents.get().projects());
    }

    /** The rod's cached plan, refreshed in the background. A first cast without one leaves the choices to BB. */
    private Plan plan(SummoningRod.Settings rod) {
        String key = key(rod);
        var plan = plans.get(key);
        var access = agents.get();
        long now = System.currentTimeMillis();
        if (access == null || plan != null && now - plan.fetched < 30_000 || waiting.getOrDefault(key, 0L) > now) return plan;
        waiting.put(key, Long.MAX_VALUE);
        var from = scope;
        access.projectExecutionOptions(project(rod)).thenCompose(defaults -> {
            String usualProvider = AgentModels.text(defaults, "providerId");
            String provider = rod.providerId().isEmpty() ? usualProvider : rod.providerId();
            boolean usual = provider.equals(usualProvider);
            return access.catalog(provider).thenApply(catalog -> {
                var models = new AgentModels();
                var choices = new JsonObject();
                choices.addProperty("providerId", provider);
                // Another provider starts from its own default model rather than this one's.
                if (usual) {
                    models.model = AgentModels.text(defaults, "model");
                    models.effort = AgentModels.text(defaults, "reasoningLevel");
                    for (String field : new String[]{"serviceTier", "permissionMode"})
                        if (!AgentModels.text(defaults, field).isEmpty()) choices.addProperty(field, AgentModels.text(defaults, field));
                }
                models.load(catalog);
                if (!models.model.isEmpty()) choices.addProperty("model", models.model);
                var levels = models.efforts();
                return new Plan(choices, provider, models.modelLabel(), levels, levels.indexOf(models.effort), now);
            });
        }).whenComplete((result, failure) -> Minecraft.getInstance().execute(() -> {
            if (scope != from) return;
            if (result != null) {
                waiting.remove(key);
                plans.put(key, result);
            } else {
                waiting.put(key, System.currentTimeMillis() + 5_000);
                LOG.debug("Summoning rod plan unavailable", failure);
            }
        }));
        return plan;
    }

    /** The level a charge has reached, or -1 before the first lights. */
    private static int level(int ticks, Plan plan) {
        if (plan == null || plan.levels.isEmpty() || ticks < GRACE) return -1;
        return Math.min(plan.levels.size() - 1, (ticks - GRACE) / STEP);
    }

    /** How far the rod has risen: steadily until the first level, then a step with each, to full height at the top one. */
    private float lift(LivingEntity entity, float partial) {
        float ticks = entity.getTicksUsingItem() + partial;
        var plan = plans.get(key(SummoningRod.settings(entity.getUseItem())));
        int level = level((int) ticks, plan);
        if (level < 0) return START * (1 - (1 - Math.min(1, ticks / GRACE)) * (1 - Math.min(1, ticks / GRACE)));
        float from = level == 0 ? START : height(level - 1, plan), to = height(level, plan);
        return Mth.lerp(smooth((ticks - GRACE - level * STEP) / RISE), from, to);
    }

    private static float height(int level, Plan plan) { return START + (1 - START) * (level + 1) / plan.levels.size(); }

    /** A rod without a project casts into this world, in the world project's white. */
    private static String color(SummoningRod.Settings rod) { return rod.hasProject() ? rod.color() : "white"; }

    private static ItemStack charging(LocalPlayer player) {
        return player != null && player.isUsingItem() && player.getUseItem().getItem() instanceof SummoningRod ? player.getUseItem() : ItemStack.EMPTY;
    }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        var player = client.player;
        if (player == null) return;
        // Choices and an armed agent belong to one world and one BB.
        var now = Arrays.asList(client.level, toomanyagents.BbSetup.get().instanceId());
        if (!now.equals(scope)) {
            scope = now;
            plans.clear();
            waiting.clear();
            armed = null;
        }
        if (armed != null && player.level().getGameTime() > armedUntil) disarm();
        hover(client);
        // Fetch ahead, so the first tap already knows its choices.
        for (var hand : InteractionHand.values())
            if (player.getItemInHand(hand).getItem() instanceof SummoningRod) plan(SummoningRod.settings(player.getItemInHand(hand)));
        var stack = charging(player);
        if (stack.isEmpty()) { chimed = -1; return; }
        if (player.getTicksUsingItem() == WIND)
            client.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.AMETHYST_BLOCK_HIT, 1.4F, 0.6F));
        var plan = plans.get(key(SummoningRod.settings(stack)));
        int level = level(player.getTicksUsingItem(), plan);
        if (level <= chimed) return;
        chimed = level;
        chimedAt = player.level().getGameTime();
        float pitch = (float) Math.pow(2, (SCALE[Math.min(level, SCALE.length - 1)] - 6) / 12.0);
        client.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_CHIME.value(), pitch, 0.55F));
        // The usual level rings a bell as well, so it can be found by ear.
        if (level == plan.usual)
            client.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BELL.value(), pitch, 0.35F));
        if (level == plan.levels.size() - 1)
            client.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.AMETHYST_BLOCK_CHIME, 1.2F, 0.9F));
    }

    // A guest's casts in flight, by nonce, newest last: their spawn requests never leave this client. Any thread.
    private static final java.util.LinkedHashMap<String, String> CASTS = new java.util.LinkedHashMap<>();

    /**
     * A guest's client: asks the host to cast the rod in hand. Only a nonce goes with the cast, and only a landing that
     * names it summons, so the host can't make this client summon what it didn't cast.
     */
    private static void castFromGuest(InteractionHand hand, String spawn) {
        String nonce = java.util.UUID.randomUUID().toString();
        synchronized (CASTS) {
            CASTS.put(nonce, spawn);
            while (CASTS.size() > 16) CASTS.remove(CASTS.keySet().iterator().next());
        }
        var message = new JsonObject();
        message.addProperty("hand", hand.name());
        message.addProperty("nonce", nonce);
        toomanyagents.GuestLink.publish("castRod", message);
    }

    /** A guest's client, any thread: summons where its own cast landed, once; a landing it didn't cast does nothing. */
    public static void landed(String nonce, BlockPos pos) {
        String spawn;
        synchronized (CASTS) { spawn = CASTS.remove(nonce); }
        if (spawn != null) Minecraft.getInstance().execute(() -> summon(spawn, pos));
    }

    private void release(LivingEntityUseItemEvent.Stop event) {
        var client = Minecraft.getInstance();
        var player = client.player;
        if (event.getEntity() != player || !(event.getItem().getItem() instanceof SummoningRod) || !toomanyagents.TooManyAgentsClient.inWorld() || agents.get() == null) return;
        var rod = SummoningRod.settings(event.getItem());
        var plan = plans.get(key(rod));
        castAt = player.level().getGameTime();
        castArm = arm(player, player.getUsedItemHand());
        if (player.getTicksUsingItem() < WIND) {
            // Not wound up: the rod just comes down.
            cast = new Cast(plan, -1, color(rod), lift(player, 0), false, false);
            return;
        }
        int level = level(player.getTicksUsingItem(), plan);
        var request = plan == null ? new JsonObject() : plan.choices.deepCopy();
        request.addProperty("projectId", project(rod));
        if (plan == null && !rod.providerId().isEmpty()) request.addProperty("providerId", rod.providerId());
        int cast = level >= 0 ? level : plan == null ? -1 : plan.usual;
        if (cast >= 0) request.addProperty("reasoningLevel", plan.levels.get(cast));
        this.cast = new Cast(plan, cast, color(rod), lift(player, 0), true, level >= 0);
        player.swing(player.getUsedItemHand());
        var hand = player.getUsedItemHand();
        var id = player.getUUID();
        String spawn = request.toString();
        var server = client.getSingleplayerServer();
        // A guest asks the host to cast as it.
        if (server == null) castFromGuest(hand, spawn);
        else server.execute(() -> {
            var caster = server.getPlayerList().getPlayer(id);
            if (caster != null) SummoningRod.cast(caster, hand, spawn);
        });
    }

    /** The rod never hurts an agent, whoever's (AgentRules.register). Hitting your own with it arms it. */
    private void hit(AttackEntityEvent event) {
        if (!(event.getEntity().getMainHandItem().getItem() instanceof SummoningRod) || !event.getEntity().level().isClientSide) return;
        String id = agentOf.apply(event.getTarget());
        if (id == null) return;
        event.setCanceled(true);
        if (event.getEntity() == Minecraft.getInstance().player) archiveHit(id, event.getTarget());
    }

    /** An attack while holding the agent key, aimed at your own agent, arms it instead, and nothing reaches the server. */
    private void keyHit(InputEvent.InteractionKeyMappingTriggered event) {
        var client = Minecraft.getInstance();
        if (!event.isAttack() || !AgentKey.held() || !(client.hitResult instanceof EntityHitResult aimed)) return;
        String id = agentOf.apply(aimed.getEntity());
        if (id == null) return;
        event.setCanceled(true);
        // As an attack the server refused.
        client.player.resetAttackStrengthTicker();
        archiveHit(id, aimed.getEntity());
    }

    /** Hitting an agent with the rod, or while holding the agent key, arms it, and a second hit soon after archives it. Neither hurts it. */
    private void archiveHit(String id, Entity body) {
        var client = Minecraft.getInstance();
        var player = client.player;
        if (agents.get() == null) return;
        var agent = agents.get().snapshot(id);
        if (AgentModels.text(agent, "conversation").equals("archived")) return;
        String name = AgentModels.text(agent, "name");
        long now = player.level().getGameTime();
        if (AgentModels.text(agent, "activity").equals("working")) {
            armed = null;
            player.displayClientMessage(Component.literal("Stop " + name + " before archiving it."), true);
            client.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BASS.value(), 0.6F, 0.6F));
        } else if (!armed(body)) {
            armed = body;
            armedUntil = now + ARMED;
            player.displayClientMessage(Component.literal("Hit again to archive " + name), true);
            player.level().playLocalSound(body.getX(), body.getY(), body.getZ(), SoundEvents.AMETHYST_BLOCK_HIT, SoundSource.PLAYERS, 1.0F, 1.2F, false);
        } else {
            armed = null;
            for (int i = 0; i < 16; i++)
                player.level().addParticle(ParticleTypes.END_ROD, body.getRandomX(0.6), body.getRandomY(), body.getRandomZ(0.6), 0, 0.04, 0);
            player.level().playLocalSound(body.getX(), body.getY(), body.getZ(), SoundEvents.ILLUSIONER_MIRROR_MOVE, SoundSource.PLAYERS, 0.8F, 1.2F, false);
            player.level().playLocalSound(body.getX(), body.getY(), body.getZ(), SoundEvents.AMETHYST_CLUSTER_BREAK, SoundSource.PLAYERS, 0.8F, 0.8F, false);
            player.displayClientMessage(Component.literal("Archived " + name), true);
            agents.get().archiveConversation(id, true).whenComplete((unused, error) -> {
                if (error == null) return;
                LOG.warn("Could not archive {}", id, error);
                client.execute(() -> player.displayClientMessage(Component.literal("Could not archive " + name + "."), true));
            });
        }
    }

    public static boolean armed(Entity body) { return body == armed && body.level().getGameTime() <= armedUntil; }

    private void hover(Minecraft client) {
        hovered = null;
        archivable = false;
        var access = agents.get();
        boolean ready = AgentKey.held() || client.player.getMainHandItem().getItem() instanceof SummoningRod;
        if (!ready || access == null || client.screen != null || !(client.hitResult instanceof EntityHitResult aimed)) return;
        String id = agentOf.apply(aimed.getEntity());
        if (id == null) return;
        hovered = aimed.getEntity();
        var agent = access.snapshot(id);
        archivable = !AgentModels.text(agent, "conversation").equals("archived") && !AgentModels.text(agent, "activity").equals("working");
    }

    /** Whether the crosshair is on one of your agents while you hold the rod or the agent key. */
    static boolean hovering() { return hovered != null; }

    /** Whether hitting this body now would arm or archive it, which its nametag shows. */
    static boolean archivable(Entity body) { return archivable && body == hovered; }

    /** Calls off an archive in waiting, and its prompt: when the wait runs out, or the player talks to an agent instead. */
    public static void disarm() {
        if (armed == null) return;
        armed = null;
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.empty(), true);
    }

    /** Places the new agent's ghost where the cast landed, waiting for its first message. */
    private static void summon(String spawn, BlockPos pos) {
        if (Minecraft.getInstance().screen != null) return;
        SpawnGhost.place(JsonParser.parseString(spawn).getAsJsonObject(), pos);
    }

    /**
     * Under the crosshair while charging: the provider, model and reasoning a release would cast, with one diamond per
     * level once the levels start, filled up to the one reached. A cast's choices stay briefly.
     */
    private void renderCharge(GuiGraphics graphics, DeltaTracker delta) {
        var client = Minecraft.getInstance();
        var player = client.player;
        if (player == null || client.options.hideGui) return;
        float partial = delta.getGameTimeDeltaPartialTick(false);
        int center = graphics.guiWidth() / 2, y = graphics.guiHeight() / 2 + 13;
        var stack = charging(player);
        Plan plan;
        int level;
        String color;
        boolean pips;
        float shown, flash;
        if (!stack.isEmpty()) {
            var rod = SummoningRod.settings(stack);
            plan = plans.get(key(rod));
            if (plan == null) return;
            int ticks = player.getTicksUsingItem();
            int reached = level(ticks, plan);
            level = reached >= 0 ? reached : plan.usual;
            color = color(rod);
            pips = reached >= 0;
            // Faint while a release would cast nothing, solid once it would.
            float wound = Mth.clamp((ticks + partial) / WIND, 0, 1);
            shown = wound * wound;
            flash = 1 - Mth.clamp((player.level().getGameTime() - chimedAt + partial) / 4F, 0, 1);
        } else {
            float since = player.level().getGameTime() - castAt + partial;
            if (cast == null || !cast.thrown || cast.plan == null || since >= SHOWN) return;
            plan = cast.plan;
            level = cast.level;
            color = cast.color;
            pips = cast.charged;
            shown = 1 - smooth(since / (SHOWN / 2F) - 1);
            flash = 1 - Mth.clamp(since / 6F, 0, 1);
        }
        // The font draws nearly transparent text opaque.
        if (shown < 0.05F) return;
        int rgb = ProjectColor.worldRgb(color);
        if (pips) {
            int n = plan.levels.size(), spacing = 8;
            for (int i = 0, x = center - (n - 1) * spacing / 2; i < n; i++, x += spacing) {
                int fill = i > level ? 0x30FFFFFF : 0xFF000000 | (i == level ? mix(rgb, 0xFFFFFF, flash) : rgb);
                diamond(graphics, x, y, 3, alpha(0x90000000, shown));
                diamond(graphics, x, y, 2, alpha(fill, shown));
            }
        }
        // [icon] Model reasoning, the reasoning in the project's color.
        var font = client.font;
        String model = plan.model, reasoning = level >= 0 ? " " + plan.levels.get(level) : "";
        int icon = ProviderIcon.textureFor(plan.provider) == null ? 0 : ProviderIcon.SIZE + 4;
        int x = center - (icon + font.width(model) + font.width(reasoning)) / 2, textY = y + 9;
        // Shadowed like the text beside it, so it reads over a bright world.
        graphics.setColor(0.25F, 0.25F, 0.25F, shown);
        ProviderIcon.render(graphics, plan.provider, x + 1, textY + 1);
        graphics.setColor(1, 1, 1, shown);
        ProviderIcon.render(graphics, plan.provider, x, textY);
        graphics.setColor(1, 1, 1, 1);
        x += icon;
        x = graphics.drawString(font, model, x, textY, alpha(0xFFFFFFFF, shown));
        graphics.drawString(font, reasoning, x - 1, textY, alpha(0xFF000000 | ProjectColor.rgb(color), shown));
    }

    private static void diamond(GuiGraphics graphics, int x, int y, int radius, int argb) {
        for (int dy = -radius; dy <= radius; dy++) {
            int half = radius - Math.abs(dy);
            graphics.fill(x - half, y + dy, x + half + 1, y + dy + 1, argb);
        }
    }

    private static int mix(int rgb, int with, float amount) {
        int r = (int) Mth.lerp(amount, rgb >> 16 & 0xFF, with >> 16 & 0xFF);
        int g = (int) Mth.lerp(amount, rgb >> 8 & 0xFF, with >> 8 & 0xFF);
        int b = (int) Mth.lerp(amount, rgb & 0xFF, with & 0xFF);
        return r << 16 | g << 8 | b;
    }

    private static int alpha(int argb, float amount) { return (int) ((argb >>> 24) * amount) << 24 | argb & 0xFFFFFF; }

    private static HumanoidArm arm(LocalPlayer player, InteractionHand hand) {
        return hand == InteractionHand.MAIN_HAND ? player.getMainArm() : player.getMainArm().getOpposite();
    }

    private static float smooth(float t) { t = Mth.clamp(t, 0, 1); return t * t * (3 - 2 * t); }

    /** Raised like a wand as it charges, then flicked down at the cast. In third person the arm simply points up. */
    private final class Hold implements IClientItemExtensions {
        @Override public HumanoidModel.ArmPose getArmPose(LivingEntity entity, InteractionHand hand, ItemStack stack) {
            return entity.isUsingItem() && entity.getUsedItemHand() == hand ? HumanoidModel.ArmPose.THROW_SPEAR : null;
        }

        @Override public boolean applyForgeHandTransform(PoseStack pose, LocalPlayer player, HumanoidArm arm, ItemStack stack, float partialTick, float equip, float swing) {
            boolean raised = player.isUsingItem() && arm(player, player.getUsedItemHand()) == arm;
            float t = (player.level().getGameTime() - castAt + partialTick) / FLICK;
            if (!raised && (t >= 1 || arm != castArm)) return false;
            int side = arm == HumanoidArm.RIGHT ? 1 : -1;
            // No equip dip: vanilla lowers the item whenever a use starts, which would bob the rod as it rises.
            pose.translate(side * 0.56F, -0.52F, -0.72F);
            float lift, thrust = 0;
            if (raised) {
                lift = lift(player, partialTick);
                // Full charge trembles like a drawn bow.
                var plan = plans.get(key(SummoningRod.settings(stack)));
                if (plan != null && level(player.getTicksUsingItem(), plan) == plan.levels.size() - 1)
                    pose.translate(0, Mth.sin((player.tickCount + partialTick) * 1.7F) * 0.004F, 0);
            } else {
                // A quick snap of the tip out toward the crosshair, then an easy return to rest.
                lift = (cast == null ? 1 : cast.lift) * (1 - smooth(t / 0.3F));
                if (cast == null || cast.thrown) thrust = t < 0.3F ? smooth(t / 0.3F) : 1 - smooth((t - 0.3F) / 0.7F);
            }
            pose.translate(side * -0.06F * lift, 0.2F * lift - 0.08F * thrust, 0.1F * lift - 0.14F * thrust);
            // Rises and leans back, tip toward the player.
            pose.mulPose(Axis.XP.rotationDegrees(16 * lift));
            pose.mulPose(Axis.ZP.rotationDegrees(side * 35 * thrust));
            return true;
        }
    }
}
