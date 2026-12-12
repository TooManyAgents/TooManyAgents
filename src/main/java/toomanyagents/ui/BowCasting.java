package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
//? if <26.4
//import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterHudLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaHudLayers;
import net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import org.slf4j.Logger;
import toomanyagents.ProjectColor;
import toomanyagents.stations.Stations;
import toomanyagents.stations.SummoningOrb;
import toomanyagents.stations.SummoningBow;

/**
 * Shooting the summoning bow. A moment into the draw it lights the provider's first bow slot, and once fully drawn it charges through the rest,
 * chiming with each (see BowSlots). The orb flies like an arrow and places a
 * new agent's ghost where it lands. Hitting an agent twice, with the bow or while holding the agent key, archives it.
 */
public final class BowCasting {
    private static final Logger LOG = LogUtils.getLogger();
    /** How many pixels of the arrow's shaft a full charge lights. */
    private static final int PIXELS = 8;
    /** Ticks per slot while charging. */
    private static final int STEP = 9;
    /** How long a hit agent waits for the second hit that archives it. */
    private static final int ARMED = 40;
    /** How quickly a shot's other slots fade from under the crosshair. */
    private static final int FADE = 8;
    /** How long a shot's pick stays bright, then how quickly it fades: as Gui fades a held item's name. */
    private static final int PICK_HOLD = 4, PICK_FADE = 10;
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
    /** How many slots your own drawn bow has lit, which its arrow shows. */
    private static int lit;
    private long chimedAt;
    private long castAt;
    private Cast cast;
    /** The charging bow's slots, read once a draw. */
    private List<BowSlots.Slot> slots;
    /** The body waiting for its second hit, outlined until the wait runs out. */
    private static Entity armed;
    private static long armedUntil;
    /** Your own agent under the crosshair while you hold the bow or the agent key, and whether a hit would archive it. */
    private static Entity hovered;
    private static boolean archivable;

    /**
     * What a cast sends, apart from the model and reasoning, and the provider's catalog its slots come from. fallback is
     * what BB would choose, shown while the provider has no slots.
     */
    private record Plan(JsonObject choices, String provider, JsonObject catalog, BowSlots.Slot fallback, long fetched) {}

    /** The last shot, fading: its slots and the one it was charged to, -1 for none. */
    private record Cast(Plan plan, List<BowSlots.Slot> slots, int level, String color) {}

    public BowCasting(IEventBus modBus, Supplier<? extends AgentUiAccess> agents, Function<Entity, String> agentOf) {
        this.agents = agents;
        this.agentOf = agentOf;
        modBus.addListener((RegisterHudLayersEvent event) -> event.registerAbove(VanillaHudLayers.CROSSHAIR,
            Identifier.fromNamespaceAndPath("too_many_agents", "bow_charge"), /*? if >=26.4 {*/graphics/*?} else {*//*(graphics, tick)*//*?}*/ -> ContainedDraw.run(graphics, "drawing the bow's charge", () -> renderCharge(graphics, /*? if >=26.4 {*/graphics.deltaTracker()/*?} else {*//*tick*//*?}*/))));
        //? if >=26.4 {
        var renderers = net.neoforged.neoforge.client.registries.DependentDeferredRegister.createEntityRenderers("too_many_agents");
        renderers.registerRenderer(Stations.SUMMONING_ORB, SummoningOrbRenderer::new);
        renderers.register(modBus);
        //?} else
        //modBus.addListener((EntityRenderersEvent.RegisterRenderers event) -> event.registerEntityRenderer(Stations.SUMMONING_ORB.get(), SummoningOrbRenderer::new));
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, this::tick);
        toomanyagents.Contained.listen(LivingEntityUseItemEvent.Stop.class, this::release);
        toomanyagents.Contained.listen(AttackEntityEvent.class, this::hit);
        toomanyagents.Contained.listen(InputEvent.InteractionKeyMappingTriggered.class, this::keyHit);
        SummoningOrb.summon = (spawn, pos, station) -> Minecraft.getInstance().execute(() -> summon(spawn, pos, station));
    }

    private static String key(SummoningBow.Settings bow) { return bow.providerId() + "|" + bow.projectId(); }

    /** The bow's project, or the default for one without. */
    private String project(SummoningBow.Settings bow) {
        return bow.hasProject() ? bow.projectId() : AgentModels.defaultProject(agents.get().projects());
    }

    /** The bow's cached plan, refreshed in the background. A first cast without one leaves the choices to BB. */
    private Plan plan(SummoningBow.Settings bow) {
        String key = key(bow);
        var plan = plans.get(key);
        var access = agents.get();
        long now = System.currentTimeMillis();
        if (access == null || plan != null && now - plan.fetched < 30_000 || waiting.getOrDefault(key, 0L) > now) return plan;
        waiting.put(key, Long.MAX_VALUE);
        var from = scope;
        access.projectExecutionOptions(project(bow)).thenCompose(defaults -> {
            String usualProvider = AgentModels.text(defaults, "providerId");
            String provider = bow.providerId().isEmpty() ? usualProvider : bow.providerId();
            boolean usual = provider.equals(usualProvider);
            return access.catalog(provider).thenApply(catalog -> {
                var choices = new JsonObject();
                choices.addProperty("providerId", provider);
                // As BB chooses: the project's model on its own provider, else the provider's default.
                var models = new AgentModels();
                if (usual) {
                    models.model = AgentModels.text(defaults, "model");
                    models.effort = AgentModels.text(defaults, "reasoningLevel");
                }
                models.load(catalog);
                // The project's service tier goes with its own provider only. A spawn fits the project's permissions to whichever it uses.
                if (usual && !AgentModels.text(defaults, "serviceTier").isEmpty()) choices.addProperty("serviceTier", AgentModels.text(defaults, "serviceTier"));
                return new Plan(choices, provider, catalog, new BowSlots.Slot(models.model, models.effort, models.modelLabel()), now);
            });
        }).whenComplete((result, failure) -> Minecraft.getInstance().execute(() -> {
            if (scope != from) return;
            if (result != null) {
                waiting.remove(key);
                plans.put(key, result);
            } else {
                waiting.put(key, System.currentTimeMillis() + 5_000);
                LOG.debug("Summoning bow plan unavailable", failure);
            }
        }));
        return plan;
    }

    /** How many pixels a drawn bow's arrow lights, one a slot. */
    static int lit(LivingEntity entity) {
        if (entity == Minecraft.getInstance().player) return lit;
        int ticks = entity.getTicksUsingItem();
        return ticks < SummoningBow.DRAW ? 0 : Math.min(PIXELS, (ticks - SummoningBow.DRAW) / STEP + 1);
    }

    /** The slot a charge has reached, or -1 before a release would shoot or without slots. */
    private static int level(int ticks, List<BowSlots.Slot> slots) {
        if (slots == null || slots.isEmpty() || ticks < SummoningBow.LOOSE) return -1;
        return Math.min(slots.size() - 1, Math.max(0, ticks - SummoningBow.DRAW) / STEP);
    }

    /** A bow without a project casts into this world, in the world project's white. */
    private static String color(SummoningBow.Settings bow) { return bow.hasProject() ? bow.color() : "white"; }

    private static ItemStack charging(LocalPlayer player) {
        return player != null && player.isUsingItem() && player.getUseItem().getItem() instanceof SummoningBow ? player.getUseItem() : ItemStack.EMPTY;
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
            if (player.getItemInHand(hand).getItem() instanceof SummoningBow) plan(SummoningBow.settings(player.getItemInHand(hand)));
        var stack = charging(player);
        if (stack.isEmpty()) { chimed = -1; lit = 0; slots = null; return; }
        var plan = plans.get(key(SummoningBow.settings(stack)));
        // Read once a draw, as soon as the plan is known.
        if (slots == null && plan != null) slots = BowSlots.of(plan.provider, plan.catalog);
        int level = level(player.getTicksUsingItem(), slots);
        // Each slot lights one more pixel of the shaft, from just behind the head.
        lit = Math.min(PIXELS, level + 1);
        if (level <= chimed) return;
        chimed = level;
        chimedAt = player.level().getGameTime();
        float pitch = (float) Math.pow(2, (SCALE[Math.min(level, SCALE.length - 1)] - 6) / 12.0);
        UiSound.play(SoundEvents.NOTE_BLOCK_BIT, pitch, 0.55F);
        if (level == slots.size() - 1)
            UiSound.play(SoundEvents.AMETHYST_BLOCK_CHIME, 1.2F, 0.9F);
    }

    // A guest's casts in flight, by nonce, newest last: their spawn requests never leave this client. Any thread.
    private static final java.util.LinkedHashMap<String, String> CASTS = new java.util.LinkedHashMap<>();

    /**
     * A guest's client: asks the host to cast the bow in hand. Only a nonce goes with the cast, and only a landing that
     * names it summons, so the host can't make this client summon what it didn't cast.
     */
    private static void castFromGuest(InteractionHand hand, String spawn, int ticks) {
        String nonce = java.util.UUID.randomUUID().toString();
        synchronized (CASTS) {
            CASTS.put(nonce, spawn);
            while (CASTS.size() > 16) CASTS.remove(CASTS.keySet().iterator().next());
        }
        var message = new JsonObject();
        message.addProperty("hand", hand.name());
        message.addProperty("nonce", nonce);
        message.addProperty("ticks", ticks);
        toomanyagents.GuestLink.publish("castBow", message);
    }

    /** A guest's client, any thread: summons where its own cast landed, once; a landing it didn't cast does nothing. */
    public static void landed(String nonce, BlockPos pos, BlockPos station) {
        String spawn;
        synchronized (CASTS) { spawn = CASTS.remove(nonce); }
        if (spawn != null) Minecraft.getInstance().execute(() -> summon(spawn, pos, station));
    }

    private void release(LivingEntityUseItemEvent.Stop event) {
        var client = Minecraft.getInstance();
        var player = client.player;
        if (event.getEntity() != player || !(event.getItem().getItem() instanceof SummoningBow) || !toomanyagents.TooManyAgentsClient.inWorld() || agents.get() == null) return;
        // Agents come from this player's BB, which isn't set up yet.
        if (!toomanyagents.BbSetup.get().view().ready()) {
            cast = null;
            if (player.getTicksUsingItem() >= SummoningBow.LOOSE) DownloadPrompt.fromWorld();
            return;
        }
        var bow = SummoningBow.settings(event.getItem());
        var plan = plans.get(key(bow));
        // Barely drawn: nothing flies, and an earlier shot's pick doesn't return.
        if (player.getTicksUsingItem() < SummoningBow.LOOSE) {
            cast = null;
            return;
        }
        var drawn = plan == null ? null : slots != null ? slots : BowSlots.of(plan.provider, plan.catalog);
        int level = level(player.getTicksUsingItem(), drawn);
        var request = plan == null ? new JsonObject() : plan.choices.deepCopy();
        request.addProperty("projectId", project(bow));
        if (plan == null && !bow.providerId().isEmpty()) request.addProperty("providerId", bow.providerId());
        var slot = level >= 0 ? drawn.get(level) : null;
        if (slot != null && !slot.model().isEmpty()) request.addProperty("model", slot.model());
        if (slot != null && !slot.effort().isEmpty()) request.addProperty("reasoningLevel", slot.effort());
        cast = plan == null ? null : new Cast(plan, drawn, level, color(bow));
        castAt = player.level().getGameTime();
        var hand = player.getUsedItemHand();
        var id = player.getUUID();
        String spawn = request.toString();
        int ticks = player.getTicksUsingItem();
        var server = client.getSingleplayerServer();
        // A guest asks the host to cast as it.
        if (server == null) castFromGuest(hand, spawn, ticks);
        else server.execute(() -> {
            var caster = server.getPlayerList().getPlayer(id);
            if (caster != null) SummoningBow.cast(caster, hand, spawn, ticks);
        });
    }

    /** The bow never hurts an agent, whoever's (AgentRules.register). Hitting your own with it arms it. */
    private void hit(AttackEntityEvent event) {
        if (!(event.getEntity().getMainHandItem().getItem() instanceof SummoningBow) || !event.getEntity().level().isClientSide()) return;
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

    /** Hitting an agent with the bow, or while holding the agent key, arms it, and a second hit soon after archives it. Neither hurts it. */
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
            toomanyagents.Compat.tell(player, Component.literal("Stop " + name + " before archiving it."), true);
            UiSound.play(SoundEvents.NOTE_BLOCK_BASS, 0.6F, 0.6F);
        } else if (!armed(body)) {
            armed = body;
            armedUntil = now + ARMED;
            toomanyagents.Compat.tell(player, Component.literal("Hit again to archive " + name), true);
            player.level().playLocalSound(body.getX(), body.getY(), body.getZ(), SoundEvents.AMETHYST_BLOCK.hitSound().orElseThrow().value(), SoundSource.PLAYERS, 1.0F, 1.2F, false);
        } else {
            armed = null;
            for (int i = 0; i < 16; i++)
                player.level().addParticle(ParticleTypes.END_ROD, body.getRandomX(0.6), body.getRandomY(), body.getRandomZ(0.6), 0, 0.04, 0);
            player.level().playLocalSound(body.getX(), body.getY(), body.getZ(), SoundEvents.ILLUSIONER_MIRROR_MOVE, SoundSource.PLAYERS, 0.8F, 1.2F, false);
            player.level().playLocalSound(body.getX(), body.getY(), body.getZ(), SoundEvents.AMETHYST_CLUSTER.breakSound().orElseThrow().value(), SoundSource.PLAYERS, 0.8F, 0.8F, false);
            toomanyagents.Compat.tell(player, Component.literal("Archived " + name), true);
            agents.get().archiveConversation(id, true).whenComplete((unused, error) -> {
                if (error == null) return;
                LOG.warn("Could not archive {}", id, error);
                client.execute(() -> toomanyagents.Compat.tell(player, Component.literal("Could not archive " + name + "."), true));
            });
        }
    }

    public static boolean armed(Entity body) { return body == armed && body.level().getGameTime() <= armedUntil; }

    private void hover(Minecraft client) {
        hovered = null;
        archivable = false;
        var access = agents.get();
        boolean ready = AgentKey.held() || client.player.getMainHandItem().getItem() instanceof SummoningBow;
        if (!ready || access == null || client.gui.screen() != null || !(client.hitResult instanceof EntityHitResult aimed)) return;
        String id = agentOf.apply(aimed.getEntity());
        if (id == null) return;
        hovered = aimed.getEntity();
        var agent = access.snapshot(id);
        archivable = !AgentModels.text(agent, "conversation").equals("archived") && !AgentModels.text(agent, "activity").equals("working");
    }

    /** Whether the crosshair is on one of your agents while you hold the bow or the agent key. */
    static boolean hovering() { return hovered != null; }

    /** Whether hitting this body now would arm or archive it, which its nametag shows. */
    static boolean archivable(Entity body) { return archivable && body == hovered; }

    /** Calls off an archive in waiting, and its prompt: when the wait runs out, or the player talks to an agent instead. */
    public static void disarm() {
        if (armed == null) return;
        armed = null;
        var player = Minecraft.getInstance().player;
        if (player != null) toomanyagents.Compat.tell(player, Component.empty(), true);
    }

    /** Places the new agent's ghost where the cast landed, or on the station it hit, waiting for its first message. */
    private static void summon(String spawn, BlockPos pos, BlockPos station) {
        if (Minecraft.getInstance().gui.screen() != null) return;
        var request = JsonParser.parseString(spawn).getAsJsonObject();
        if (station == null || !StationSpawn.cast(request, station)) SpawnGhost.place(request, pos);
    }

    /**
     * Under the crosshair while charging: the provider's slots listed, the one a release would shoot bright with the
     * provider's icon beside it, the rest dim. Without slots, what BB would choose and where to choose your own. Shown
     * once a release would shoot. On the shot the rest fade quickly, and its pick stays a moment, then fades.
     */
    private void renderCharge(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        var client = Minecraft.getInstance();
        var player = client.player;
        if (player == null || client.gui.hud.isHidden()) return;
        float partial = delta.getGameTimeDeltaPartialTick(false);
        var stack = charging(player);
        boolean charging = !stack.isEmpty();
        Plan plan;
        List<BowSlots.Slot> slots;
        int level;
        String color;
        // The pick's brightness and the rest's.
        float shown, rest, flash;
        if (charging) {
            var bow = SummoningBow.settings(stack);
            plan = plans.get(key(bow));
            slots = this.slots;
            int ticks = player.getTicksUsingItem();
            if (plan == null || slots == null || ticks < SummoningBow.LOOSE) return;
            level = level(ticks, slots);
            color = color(bow);
            shown = 1;
            rest = 0.4F;
            flash = 1 - Math.clamp((player.level().getGameTime() - chimedAt + partial) / 4F, 0, 1);
        } else {
            float since = player.level().getGameTime() - castAt + partial;
            if (cast == null || since >= PICK_HOLD + PICK_FADE) return;
            plan = cast.plan;
            slots = cast.slots;
            level = cast.level;
            color = cast.color;
            shown = Math.min(1, 1 - (since - PICK_HOLD) / PICK_FADE);
            rest = 0.4F * Math.clamp(1 - since / FADE, 0, 1);
            flash = 1 - Math.clamp(since / 4F, 0, 1);
        }
        boolean none = slots.isEmpty();
        if (none) slots = List.of(plan.fallback.model().isEmpty() ? new BowSlots.Slot("", "", "Default") : plan.fallback);
        var font = client.font;
        int width = 0;
        for (var slot : slots) width = Math.max(width, font.width(slot.label()));
        int x = graphics.guiWidth() / 2 - width / 2, top = graphics.guiHeight() / 2 + 12, row = font.lineHeight + 1;
        int at = Math.max(level, 0), rgb = ProjectColor.rgb(color);
        for (int i = 0; i < slots.size(); i++) {
            // The slot a release would shoot, model in white and reasoning in the project's color; the rest dim.
            float bright = i == at ? shown : rest;
            // Text nearly transparent draws opaque.
            if (bright < 0.05F) continue;
            var slot = slots.get(i);
            int y = top + i * row;
            String model = slot.modelLabel() + " ";
            graphics.text(font, model, x, y, alpha(0xFFFFFFFF, bright));
            graphics.text(font, slot.effort(), x + font.width(model), y, alpha(0xFF000000 | (i == at ? mix(rgb, 0xFFFFFF, flash) : 0xFFFFFF), bright));
        }
        if (none && shown > 0.1F) {
            String hint = "Choose presets in mod settings";
            graphics.text(font, hint, graphics.guiWidth() / 2 - font.width(hint) / 2, top + row + 2, alpha(0xFFFFFFFF, shown * 0.5F));
        }
        // The provider's icon marks the slot, shadowed like the text beside it so it reads over a bright world.
        int iconX = x - ProviderIcon.SIZE - 4, iconY = top + at * row;
        ProviderIcon.render(graphics, plan.provider, iconX + 1, iconY + 1, alpha(0xFF404040, shown));
        ProviderIcon.render(graphics, plan.provider, iconX, iconY, alpha(0xFFFFFFFF, shown));
    }

    private static int mix(int rgb, int with, float amount) {
        int r = (int) Mth.lerp(amount, rgb >> 16 & 0xFF, with >> 16 & 0xFF);
        int g = (int) Mth.lerp(amount, rgb >> 8 & 0xFF, with >> 8 & 0xFF);
        int b = (int) Mth.lerp(amount, rgb & 0xFF, with & 0xFF);
        return r << 16 | g << 8 | b;
    }

    private static int alpha(int argb, float amount) { return (int) ((argb >>> 24) * amount) << 24 | argb & 0xFFFFFF; }

}
