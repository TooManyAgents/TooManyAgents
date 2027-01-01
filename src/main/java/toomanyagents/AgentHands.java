package toomanyagents;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.datafixers.util.Either;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.server.network.TextFilter;
import net.minecraft.tags.TagKey;
import net.minecraft.util.StringUtil;
import net.minecraft.util.Unit;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.Player.BedSleepingProblem;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.monster.Strider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.ContainerSynchronizer;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.HorseInventoryMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.BoatItem;
import net.minecraft.world.item.ArmorStandItem;
import net.minecraft.world.item.EndCrystalItem;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.MinecartItem;
import net.minecraft.world.item.HangingEntityItem;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.component.WritableBookContent;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.BedBlock;
//? if >=26.3 {
import net.minecraft.world.attribute.BedRule;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.entity.SignTextSlot;
//?}
//? if >=1.21.6 {
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
//?}
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.living.LivingEquipmentChangeEvent;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.HashSet;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Consumer;

/** Native player interactions for one visible body. Never added to the world or player list. */
public final class AgentHands extends FakePlayer {
    java.util.function.BiConsumer<Component, Boolean> messageSink;
    int forwardedTakes;
    Consumer<JsonObject> presentationSink;
    Consumer<net.minecraft.network.protocol.Packet<?>> soundSink;
    Consumer<net.minecraft.network.protocol.Packet<?>> blockEventSink;
    Consumer<net.minecraft.world.item.Item> breakSink;
    private JsonObject tablist = JsonState.object("header", "", "footer", "");
    private final Mob body;
    private final EnumMap<EquipmentSlot, ItemStack> previousEquipment = new EnumMap<>(EquipmentSlot.class);
    // What the body holds instead of the selected item while building; display only.
    private ItemStack shown;
    private BlockPos miningPos;
    private BlockState miningState;
    private Direction miningFace;
    // Whether the script named the face; otherwise digging continues through whichever face is in view, as for a player.
    private boolean miningFaceNamed;
    private float miningProgress;
    private int lastMiningTick = -1;
    private boolean miningNeedsStop;
    private int lastHandsTick = -1;
    private long nextMeleeAttackTick;
    private net.minecraft.world.entity.projectile.FishingHook scriptFishing;
    private net.minecraft.world.level.block.entity.SignBlockEntity editedSign;
    private long signEditorExpires, signEditorSequence;
    private InteractionHand nativeUseHand;
    private ItemStack creativeUseStack = ItemStack.EMPTY;
    private String nativeUseOutcome = "idle";
    private int nextMenuId;
    private BlockPos menuOrigin;
    private Entity menuEntity;
    private AbstractContainerMenu observedMenu;
    private long menuGeneration;
    private Component menuTitle;
    private int[] menuProperties = new int[0];
    private boolean merchantMetadataKnown;
    private int selectedTrade;
    private boolean closed;
    private final java.util.function.Supplier<BodySettings.Mode> mode;
    /** Whether the body takes damage and gets hungry; its owner sets this. */
    java.util.function.BooleanSupplier mortal = () -> false;
    // Each body's open hands, which save into it as it is saved (EntitySaveMixin). Server thread only.
    private static final java.util.Map<Mob, AgentHands> open = new java.util.IdentityHashMap<>();

    /**
     * A zombie villager an agent cured remembers it, as one a player cured does: vanilla looks for the curer among the
     * level's players, where hands never are.
     */
    static void cured(net.neoforged.neoforge.event.entity.living.LivingConversionEvent.Post event) {
        if (!(event.getEntity() instanceof net.minecraft.world.entity.monster.zombie.ZombieVillager zombie)
            || !(event.getOutcome() instanceof net.minecraft.world.entity.npc.villager.Villager villager)
            || !(villager.level() instanceof ServerLevel level)) return;
        //? if >=1.21.6 {
        var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
        zombie.saveWithoutId(output);
        var saved = output.buildResult();
        //?} else {
        /*var saved = new CompoundTag();
        zombie.addAdditionalSaveData(saved);
        *///?}
        var curer = Nbt.uuid(saved, "ConversionPlayer");
        if (curer == null) return;
        for (var hands : open.values()) if (hands.getUUID().equals(curer))
            level.onReputationEvent(net.minecraft.world.entity.ai.village.ReputationEventType.ZOMBIE_VILLAGER_CURED, hands, villager);
    }

    /** A body's open hands, or null when it has none or isn't an agent's body. */
    public static AgentHands of(Entity body) { return open.get(body); }

    Mob visibleBody() { return body; }
    String agentId() { return Nbt.string(body.getPersistentData(), "too_many_agents_agent"); }
    /** The player whose agent this is, or null for no one (see Stations.owner). */
    public UUID owner() { return owner(body); }

    /** Whose agent a body is, from its owner tag (Stations.owner). */
    static UUID owner(net.minecraft.world.entity.Entity body) {
        return toomanyagents.stations.Stations.owner(Nbt.string(body.getPersistentData(), "too_many_agents_owner"));
    }
    /** The agent's game mode, from its record. */
    BodySettings.Mode mode() { return mode.get(); }

    public Mob body() { return body; }

    /** Query only: do not sync, open or close a menu during native recounting. */
    boolean isContainerOpener(ServerLevel level, net.minecraft.world.phys.AABB bounds) {
        return !closed && body.isAlive() && !body.isRemoved()
            && body.level() == level && level() == level && !isSpectator()
            && containerMenu != inventoryMenu && bounds.intersects(getBoundingBox());
    }

    /** Who owns what this player tames: for an agent's hands, the player it works for, so vanilla handles the pet from then on. */
    public static Player tamer(Player tamer) {
        if (!(tamer instanceof AgentHands hands)) return tamer;
        var id = hands.owner();
        var player = id == null ? null : hands.getServer().getPlayerList().getPlayer(id);
        return player != null ? player : tamer;
    }

    /** The player an agent's body acts as: its hands, and its stand-in in AgentPresence. */
    static GameProfile profile(Mob body) {
        return new GameProfile(UUID.nameUUIDFromBytes(("too_many_agents-hands:" + body.getUUID()).getBytes(StandardCharsets.UTF_8)), "[TooManyAgents]");
    }

    AgentHands(Mob body, java.util.function.Supplier<BodySettings.Mode> mode) {
        super((ServerLevel) body.level(), profile(body));
        this.body = body;
        this.mode = mode;
        requireThread();
        syncBody();
        restore();
        observeMenu(getInventory().getDisplayName());
        save();
        open.put(body, this);
    }

    /** Whether any agent's body is in this level. Only a recorded body can be one (AgentRules.isAgent). */
    public static boolean anyBodyIn(ServerLevel level) {
        for (var id : AgentLocations.get(level.getServer()).entries.keySet()) if (level.getEntity(id) != null) return true;
        return false;
    }

    /** As Minecraft saves an entity: if it is a body with open hands, they save into it first. */
    public static void saving(Entity entity) {
        if (!(entity instanceof Mob mob) || !(mob.level() instanceof ServerLevel level) || !level.getServer().isSameThread()) return;
        var hands = open.get(mob);
        if (hands == null) return;
        // A failed save keeps the last one, and must not stop Minecraft saving the body.
        try { hands.save(); }
        catch (RuntimeException failure) { com.mojang.logging.LogUtils.getLogger().warn("Could not save the hands of agent body {}", mob.getStringUUID(), failure); }
    }

    /** Observe only supported packets addressed to this body's no-op connection. */
    public void observePresentation(net.minecraft.network.protocol.Packet<?> packet) {
        if (!(packet instanceof net.minecraft.network.protocol.game.ClientboundTabListPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundClearTitlesPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundSoundPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundSoundEntityPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundBlockEventPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket)) return;
        requireThread();
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundBlockEventPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket) {
            if (blockEventSink != null) blockEventSink.accept(packet);
            return;
        }
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundSoundPacket
            || packet instanceof net.minecraft.network.protocol.game.ClientboundSoundEntityPacket) {
            if (soundSink != null) soundSink.accept(packet);
            return;
        }
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundTabListPacket value) {
            var next = new JsonObject();
            next.add("header", componentJson(value.header()));
            next.add("footer", componentJson(value.footer()));
            if (next.toString().length() > 65536) throw error("tablist_too_large");
            tablist = next;
            return;
        }
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket value) {
            sendSystemMessage(value.text(), true);
            return;
        }
        if (presentationSink == null) return;
        JsonObject event;
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket value) {
            event = JsonState.object("kind", "title", "type", "title");
            event.add("message", componentJson(value.text()));
        } else if (packet instanceof net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket value) {
            event = JsonState.object("kind", "title", "type", "subtitle");
            event.add("message", componentJson(value.text()));
        } else if (packet instanceof net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket value) {
            event = JsonState.object("kind", "title_times", "fadeIn", value.getFadeIn(),
                "stay", value.getStay(), "fadeOut", value.getFadeOut());
        } else if (packet instanceof net.minecraft.network.protocol.game.ClientboundClearTitlesPacket) {
            event = JsonState.object("kind", "title_clear");
        } else return;
        presentationSink.accept(event);
    }

    private com.google.gson.JsonElement componentJson(Component component) {
        return ComponentSerialization.CODEC.encodeStart(
            level().registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE), component).getOrThrow();
    }

    //? if <26.1 {
    /*@Override public void displayClientMessage(Component message, boolean actionBar) {
        if (messageSink != null) messageSink.accept(message, actionBar);
    }
    *///?}

    @Override public void sendSystemMessage(Component message, boolean overlay) {
        if (messageSink != null) messageSink.accept(message, overlay);
    }

    // 26.3's player has neither; on 1.21.1 these replace its own, with the same result.
    public MinecraftServer getServer() { return serverLevel().getServer(); }

    public ServerLevel serverLevel() { return (ServerLevel) level(); }

    // A worn-out item: the action that wore it out names it.
    @Override public void onEquippedItemBroken(/*? if >=26.3 {*/ ItemStack /*?} else {*/ /*net.minecraft.world.item.Item*//*?}*/ item, EquipmentSlot slot) {
        super.onEquippedItemBroken(item, slot);
        if (breakSink != null) breakSink.accept(/*? if >=26.3 {*/ item.getItem() /*?} else {*/ /*item*//*?}*/);
    }

    // Dominant arm belongs to the visible body, not the Player-shaped proxy.
    @Override public net.minecraft.world.entity.HumanoidArm getMainArm() {
        return body == null ? super.getMainArm() : body.getMainArm();
    }

    // Native held-item use sees the real rider without adding a proxy passenger.
    @Override public Entity getVehicle() {
        return body == null ? super.getVehicle() : body.getVehicle();
    }

    // What it throws or shoots starts with the motion of the body, or of what the body rides, and spares them until it
    // has left them, as a player's does: thrown down from a fall, it would otherwise be overtaken and land on its thrower.
    @Override public Entity getRootVehicle() { return body == null ? super.getRootVehicle() : body.getRootVehicle(); }
    @Override public Vec3 getKnownMovement() {
        if (body == null) return super.getKnownMovement();
        return (body.getVehicle() != null ? body.getVehicle() : body).getKnownMovement();
    }

    @Override public Entity getControlledVehicle() {
        if (body == null) return super.getControlledVehicle();
        Entity vehicle = body.getControlledVehicle();
        if (vehicle instanceof Pig || vehicle instanceof Strider) {
            // The native Mob-controller fallback omits the Player saddle/stick checks.
            if (!vehicle.isAlive() || vehicle.isRemoved() || vehicle.level() != body.level()
                || vehicle.getFirstPassenger() != body || vehicle.getControllingPassenger() != body)
                return null;
            if (vehicle instanceof Pig pig && (!pig.isSaddled() || !isHolding(Items.CARROT_ON_A_STICK)))
                return null;
            if (vehicle instanceof Strider strider && (!strider.isSaddled() || !isHolding(Items.WARPED_FUNGUS_ON_A_STICK)))
                return null;
        }
        return vehicle;
    }

    // Effects are the body's. What vanilla asks of the player's, it asks of them: Haste and Mining Fatigue as it mines.
    @Override public boolean hasEffect(net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> effect) {
        return body == null ? super.hasEffect(effect) : body.hasEffect(effect);
    }
    @Override public net.minecraft.world.effect.MobEffectInstance getEffect(net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> effect) {
        return body == null ? super.getEffect(effect) : body.getEffect(effect);
    }

    // Whatever names the player behind a deed names the agent: a death message, a signed book's author.
    @Override public Component getName() { return body == null ? super.getName() : body.getName(); }
    @Override public Component getDisplayName() { return body == null ? super.getDisplayName() : body.getDisplayName(); }

    /** Armour a dispenser puts on the body goes on the hands, which dress the body. */
    public void dispensed(EquipmentSlot slot, ItemStack armour) {
        setItemSlot(slot, armour);
        save();
    }

    // The body is what's in water, which a Riptide trident asks of its player.
    @Override public boolean isInWater() { return body == null ? super.isInWater() : body.isInWater(); }

    // What an item does to its player's place and motion, it does to the body: Riptide's launch, an ender pearl's landing.
    @Override public void push(double x, double y, double z) { body.push(x, y, z); }
    @Override public void move(net.minecraft.world.entity.MoverType type, Vec3 by) { body.move(type, by); }
    @Override public void resetFallDistance() {
        super.resetFallDistance();
        if (body != null) body.resetFallDistance();
    }
    //? if >=1.21.2 {
    @Override public ServerPlayer teleport(net.minecraft.world.level.portal.TeleportTransition to) {
        if (to.newLevel() == body.level()) {
            body.stopRiding();
            body.teleportTo(to.position().x, to.position().y, to.position().z);
        }
        return this;
    }
    //?} else {
    /*@Override public Entity changeDimension(net.minecraft.world.level.portal.TeleportTransition to) {
        if (to.newLevel() == body.level()) {
            body.stopRiding();
            body.teleportTo(to.pos().x, to.pos().y, to.pos().z);
        }
        return this;
    }
    *///?}

    private float spinDamage;
    /** A Riptide launch spins the body, which hits the first creature it touches (AgentSpinAttackMixin). */
    @Override public void startAutoSpinAttack(int ticks, float damage, ItemStack trident) {
        spinDamage = damage;
        body.autoSpinAttackTicks = ticks;
        body.setLivingEntityFlag(4, true);
    }

    /** The spinning body's hit, as Player.attack makes a spinning player's. */
    public void spinHit(LivingEntity target) {
        if (!CommonHooks.onPlayerAttackTarget(this, target)) return;
        Compat.hurtBy(target, this, 100);
        var source = body.damageSources().mobAttack(body);
        if (hurt(target, source, getEnchantedDamage(target, spinDamage, source))) EnchantmentHelper.doPostAttackEffects(serverLevel(), target, source);
    }

    @Override public boolean isEyeInFluid(TagKey<Fluid> fluid) {
        return body == null ? super.isEyeInFluid(fluid) : body.isEyeInFluid(fluid);
    }

    void syncBody() {
        requireThread();
        if (body.isDeadOrDying()) throw error("character_dead");
        if (closed || body.isRemoved() || !body.isAlive()) throw error("character_missing_or_unloaded");
        if (body.level() != level()) throw error("character_dimension_changed");
        reconcileNativeUse();
        // Vanilla reach/mining/projectiles use player eyes. Match the actual NPC viewpoint.
        setPos(body.getX(), body.getEyeY() - getEyeHeight(), body.getZ());
        setYRot(body.getViewYRot(1));
        setYHeadRot(body.getViewYRot(1));
        setYBodyRot(body.getYRot());
        setXRot(body.getXRot());
        setOnGround(body.onGround());
        setShiftKeyDown(body.isShiftKeyDown());
        var mode = mode().gameType();
        if (gameMode.getGameModeForPlayer() != mode) gameMode.changeGameModeForPlayer(mode);
        getAbilities().flying = false;
        syncEquipment();
    }

    // Vanilla's hunger runs on these hands for the body: food heals it and starving hurts it.
    @Override public void heal(float amount) { body.heal(amount); }
    @Override public boolean canHealNaturally() { return body.getHealth() > 0 && body.getHealth() < body.getMaxHealth(); }
    //? if >=26.4 {
    // Since 26.4 food heals through healNaturally, which sets health itself.
    @Override public void healNaturally(float amount) { if (canHealNaturally()) heal(amount); }
    //?}
    //? if >=1.21.2 {
    @Override public boolean hurtServer(ServerLevel level, net.minecraft.world.damagesource.DamageSource source, float amount) { return body.hurtServer(level, source, amount); }
    //?} else
    //@Override public boolean hurt(net.minecraft.world.damagesource.DamageSource source, float amount) { return body.hurt(source, amount); }

    /** Hurts an entity on the server: whether it took the damage. */
    private boolean hurt(Entity target, net.minecraft.world.damagesource.DamageSource source, float amount) {
        //? if >=1.21.2 {
        return target.hurtServer(serverLevel(), source, amount);
        //?} else
        //return target.hurt(source, amount);
    }
    // Invulnerable bodies don't tire; food they had stays.
    @Override public void causeFoodExhaustion(float exhaustion) { if (mortal.getAsBoolean()) super.causeFoodExhaustion(exhaustion); }

    /** Vanilla wears only a player's armor, and the body wears copies; wear the real pieces. */
    void wearArmor(net.minecraft.world.damagesource.DamageSource source, float amount) {
        // The helmet wears by the hit before its own quarter off.
        if (source.is(net.minecraft.tags.DamageTypeTags.DAMAGES_HELMET)) hurtHelmet(source, amount / 0.75F);
        hurtArmor(source, amount);
    }

    /** Advance use, cooldowns and a mortal body's hunger; not movement, damage, player AI, or mining. */
    void tickHands() {
        syncBody();
        int tick = getServer().getTickCount();
        if (tick == lastHandsTick) return;
        lastHandsTick = tick;
        tickCount++;
        if (body.isSleeping() && level().isBrightOutside()) wakeBody();
        if (takeXpDelay > 0) takeXpDelay--;
        getCooldowns().tick();
        if (mortal.getAsBoolean()) tickHunger();
        tickEffects();
        EnchantmentHelper.tickEffects(serverLevel(), this);
        if (isUsingItem()) {
            var held = getItemInHand(getUsedItemHand());
            if (CommonHooks.canContinueUsing(useItem, held)) useItem = held;
            if (held == useItem) updateUsingItem(useItem);
            else stopUsingItem();
        }
        if (containerMenu != inventoryMenu && !validMenu()) closeContainer();
        containerMenu.broadcastChanges();
        // The body shows what the hands now hold; the hands save only when the body is saved (saving).
        syncEquipment();
    }

    // A player's hunger: FoodData, plus Player.aiStep's regeneration on Peaceful.
    private void tickHunger() {
        tireByMoving();
        // Hunger and Saturation work only on players; the body wears them and the hands feel them.
        var hunger = body.getEffect(net.minecraft.world.effect.MobEffects.HUNGER);
        if (hunger != null) causeFoodExhaustion(0.005F * (hunger.getAmplifier() + 1));
        var saturation = body.getEffect(net.minecraft.world.effect.MobEffects.SATURATION);
        if (saturation != null) getFoodData().eat(saturation.getAmplifier() + 1, 1.0F);
        // Starvation stops at a health threshold the hands read from themselves.
        setHealth(Math.min(body.getHealth(), getMaxHealth()));
        var food = getFoodData();
        food.tick(this);
        if (level().getDifficulty() != net.minecraft.world.Difficulty.PEACEFUL
            || !AgentRules.NATURAL_REGENERATION.on(getServer())) return;
        if (canHealNaturally() && tickCount % 20 == 0) heal(1.0F);
        if (food.getSaturationLevel() < 20.0F && tickCount % 20 == 0) food.setSaturation(food.getSaturationLevel() + 1.0F);
        if (food.needsFood() && tickCount % 10 == 0) food.setFoodLevel(food.getFoodLevel() + 1);
    }

    private Vec3 lastBodyPosition;
    /** The body moves itself, not the hands, so the hands tire as a player's movement would: swimming and sprinting. */
    private void tireByMoving() {
        var position = body.position();
        var last = lastBodyPosition;
        lastBodyPosition = position;
        if (last == null) return;
        double moved = position.distanceTo(last), flat = position.subtract(last).horizontalDistance();
        // A teleport isn't movement.
        if (moved > 10) return;
        if (body.isSwimming() || body.isEyeInFluid(net.minecraft.tags.FluidTags.WATER)) causeFoodExhaustion(0.01F * (float) moved);
        else if (body.isInWater()) causeFoodExhaustion(0.01F * (float) flat);
        else if (body.onGround() && body.isSprinting()) causeFoodExhaustion(0.1F * (float) flat);
    }

    JsonObject beginMine(BlockPos pos) { return beginMine(pos, null); }

    JsonObject beginMine(BlockPos pos, Direction face) {
        syncBody();
        cancelMine();
        requireNotUsingItem();
        var hit = checkedHit(pos, face);
        var state = serverLevel().getBlockState(pos);
        if (state.isAir()) throw error("mine_target_is_air");
        // A player can't target a fluid; mining one would only run until the action times out.
        if (state.getBlock() instanceof LiquidBlock) throw error("mine_target_is_fluid");
        if (!isCreative() && state.getDestroySpeed(level(), pos) < 0) throw error("block_is_unbreakable");
        if (blockActionRestricted(level(), pos, gameMode.getGameModeForPlayer())) throw error("block_action_restricted: Adventure mode doesn't let you break this block");
        // A ward, on or off, is never an agent's to break.
        if (state.getBlock() instanceof toomanyagents.wards.GuardianWardBlock)
            throw error("ward_is_players_only: agents can't break a ward, on or off, and only a player can remove one");
        requireUnwarded(pos);
        var event = CommonHooks.onLeftClickBlock(this, pos, hit.getDirection(), ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK);
        if (event.isCanceled() || event.getUseItem().isFalse()) throw error("mining_denied_by_event");
        miningPos = pos.immutable();
        miningState = state;
        miningFace = hit.getDirection();
        miningFaceNamed = face != null;
        miningProgress = 0;
        miningNeedsStop = false;
        lastMiningTick = getServer().getTickCount();
        if (!isCreative()) {
            EnchantmentHelper.onHitBlock(serverLevel(), getMainHandItem(), this, this, EquipmentSlot.MAINHAND,
                hit.getLocation(), state, slot -> onEquippedItemBroken(slot, EquipmentSlot.MAINHAND));
            if (!event.getUseBlock().isFalse()) state.attack(level(), pos, this);
            // The hit itself can change the block, as it lights redstone ore: that is the block being mined.
            miningState = serverLevel().getBlockState(pos);
        }
        Compat.swing(body, InteractionHand.MAIN_HAND);
        if (isCreative()) return finishMine();
        return advanceMine();
    }

    JsonObject tickMine() { return tickMine(false); }

    JsonObject tickMine(boolean observeRemoval) {
        syncBody();
        if (miningPos == null) throw error("no_active_mining");
        try {
            checkBlockAccess(miningPos);
            if (observeRemoval && serverLevel().getBlockState(miningPos).isAir()) {
                if (!isWithinBlockInteractionRange(miningPos, 0)) throw error("block_out_of_reach");
                if (!clearLine(Vec3.atCenterOf(miningPos))) throw error("block_face_obstructed");
                var pos = miningPos;
                var result = miningResult("completed");
                result.addProperty("detail", "target_removed");
                result.addProperty("brokenByBody", false);
                // Stop the established dig without claiming a harvest or invoking destroyBlock.
                cancelMine();
                save();
                if (!serverLevel().getBlockState(pos).isAir()) throw error("mining_target_changed");
                return result;
            }
            // Pushed by water or a creature, or falling, the body can drift out of reach of a dig it started in reach.
            if (!isWithinBlockInteractionRange(miningPos, 0)) throw error(String.format(java.util.Locale.ROOT,
                "block_out_of_reach: you moved to %.2f blocks from it while digging, and reach is %.2f; approach it again",
                Math.sqrt(new AABB(miningPos).distanceToSqr(getEyePosition())), blockInteractionRange()));
            miningFace = checkedHit(miningPos, miningFaceNamed ? miningFace : null).getDirection();
            if (serverLevel().getBlockState(miningPos) != miningState) throw error("mining_target_changed");
            int tick = getServer().getTickCount();
            if (tick == lastMiningTick) return miningResult("mining");
            lastMiningTick = tick;
            Compat.swing(body, InteractionHand.MAIN_HAND);
            // The swing is observed, and a script that can't take the observation is released, ending this dig.
            if (miningPos == null) throw error("no_active_mining");
            return advanceMine();
        } catch (RuntimeException failure) {
            cancelMine();
            throw failure;
        }
    }

    private JsonObject advanceMine() {
        if (serverLevel().getBlockState(miningPos) != miningState) {
            cancelMine();
            throw error("mining_target_changed");
        }
        float step = miningState.getDestroyProgress(this, level(), miningPos);
        // Zero-hardness blocks return positive infinity: vanilla treats that as an instant break.
        if (Float.isNaN(step) || step <= 0) {
            cancelMine();
            throw error("block_cannot_be_mined_with_current_tool");
        }
        miningProgress += step;
        if (miningProgress >= 1) return finishMine();
        miningNeedsStop = true;
        serverLevel().destroyBlockProgress(body.getId(), miningPos, Math.min(9, (int) (miningProgress * 10)));
        save();
        return miningResult("mining");
    }

    private JsonObject finishMine() {
        miningFace = checkedHit(miningPos, miningFaceNamed ? miningFace : null).getDirection();
        var pos = miningPos;
        var before = miningState;
        // destroyBlock implements NeoForge BreakEvent, harvest checks, durability, drops and enchantments.
        boolean accepted;
        try {
            if (miningNeedsStop) {
                var stopped = CommonHooks.onLeftClickBlock(this, pos, miningFace, ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK);
                if (stopped.isCanceled() || stopped.getUseItem().isFalse()) throw error("mining_denied_by_event");
            }
            accepted = gameMode.destroyBlock(pos);
        }
        finally {
            serverLevel().destroyBlockProgress(body.getId(), pos, -1);
            miningPos = null;
            miningState = null;
            save();
        }
        if (!accepted || serverLevel().getBlockState(pos) == before) throw error("block_break_rejected: the game refused to break it"
            + (getMainHandItem().isEmpty() ? "" : " with your " + name(getMainHandItem()) + " in hand"));
        var result = status("completed");
        result.add("position", Observations.position(Vec3.atLowerCornerOf(pos)));
        result.addProperty("progress", 1);
        result.addProperty("face", miningFace.get3DDataValue());
        return result;
    }

    void cancelMine() {
        requireThread();
        if (miningPos == null) return;
        var pos = miningPos;
        var face = miningFace;
        // Cleanup owns this attempt even if a native hook throws; do not replay it.
        miningPos = null;
        miningState = null;
        miningProgress = 0;
        try {
            CommonHooks.onLeftClickBlock(this, pos, face, ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK);
        } finally {
            serverLevel().destroyBlockProgress(body.getId(), pos, -1);
        }
    }

    /** Throws why the body can't hit this block (or face), if it can't. */
    BlockHitResult requireBlockReachable(BlockPos pos, Direction face) {
        syncBody();
        return checkedHit(pos, face);
    }

    // Placing against a face: in view, or else, for the top of a block whose bottom is below the eyes, the empty
    // cell above it is, as a player whose eyes are below the top of a block still aims into the space above it.
    BlockHitResult requireBlockPlaceable(BlockPos pos, Direction face) {
        syncBody();
        var into = intoFace(getEyePosition(), pos, face);
        if (into != null) { checkBlockAccess(pos); if (isWithinBlockInteractionRange(pos, 0)) return into; }
        return checkedHit(pos, face);
    }

    private BlockHitResult intoFace(Vec3 eye, BlockPos pos, Direction face) {
        // Any other face, or a top seen from below the block, would be reached from behind, around the block.
        if (face != Direction.UP || eye.y <= pos.getY()) return null;
        var cell = Vec3.atCenterOf(pos.relative(face));
        if (!loadedLine(eye, cell)) return null;
        if (level().clip(new ClipContext(eye, cell, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, body)).getType() == HitResult.Type.BLOCK) return null;
        return new BlockHitResult(Vec3.atCenterOf(pos).relative(face, 0.5), face, pos, false);
    }

    boolean canReach(Entity target) { return canReach(target, 0); }

    /** Why the body can't reach this creature or thing to use it: too far, or something solid in the way. */
    String unreachable(Entity target) {
        if (!isWithinEntityInteractionRange(target, 0)) return String.format(java.util.Locale.ROOT, "target_out_of_reach: %.1f blocks from your eyes, reach is %.1f; approach it first",
            Math.sqrt(target.getBoundingBox().distanceToSqr(getEyePosition())), entityInteractionRange());
        var hit = level().clip(new ClipContext(getEyePosition(), target.getBoundingBox().getCenter(), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, body));
        return hit.getType() == HitResult.Type.BLOCK ? "target_obstructed: " + name(level().getBlockState(hit.getBlockPos())) + " at " + at(hit.getBlockPos())
            + " is between your eyes and it; move to where you can see it" : "target_out_of_reach";
    }

    /** Within a player's reach, less this margin, with nothing solid in the way. */
    boolean canReach(Entity target, double margin) {
        syncBody();
        // A leash knot sits inside its fence post, which mustn't hide it.
        var within = target instanceof net.minecraft.world.entity.decoration.BlockAttachedEntity attached ? attached.getPos() : null;
        var box = target.getBoundingBox();
        // Its middle, or else its top, as a player clicks the top of a boat below a bank that hides the rest.
        return target != body && target.isAlive() && target.level() == level() && isWithinEntityInteractionRange(target, -margin)
            && (clearLine(box.getCenter(), within) || clearLine(new Vec3(box.getCenter().x, box.maxY - 0.01, box.getCenter().z), within));
    }

    JsonObject useBlock(BlockPos pos, Direction face, boolean secondaryUse) {
        return useBlock(pos, face, secondaryUse, null, InteractionHand.MAIN_HAND, null, InteractionHand.MAIN_HAND, true);
    }

    JsonObject useBlock(BlockPos pos, Direction face, boolean secondaryUse, Vec3 cursorPos,
                       InteractionHand hand, BlockPos expectedDestination, InteractionHand swingHand, boolean showHand) {
        syncBody();
        requireIdleHands();
        boolean placing = face != null && getItemInHand(hand).getItem() instanceof net.minecraft.world.item.BlockItem;
        var hit = placing ? requireBlockPlaceable(pos, face) : checkedHit(pos, face);
        if (cursorPos != null) {
            if (!Double.isFinite(cursorPos.x) || !Double.isFinite(cursorPos.y) || !Double.isFinite(cursorPos.z)
                || cursorPos.x < 0 || cursorPos.x > 1 || cursorPos.y < 0 || cursorPos.y > 1
                || cursorPos.z < 0 || cursorPos.z > 1) throw error("invalid_block_cursor_position");
            // Preserve the supplied block-local click point after native reach,
            // loaded-line and visible-face checks, including partial block shapes.
            hit = new BlockHitResult(Vec3.atLowerCornerOf(pos).add(cursorPos), hit.getDirection(), pos, false);
        }
        // Only a player's hand switches a ward.
        if (toomanyagents.wards.GuardianWardBlock.onButton(level().getBlockState(pos), pos, hit)) throw error("block_is_warded");
        if (!getItemInHand(hand).isItemEnabled(level().enabledFeatures())) throw error("item_is_disabled");
        BlockPlaceContext placement = null;
        if (getItemInHand(hand).getItem() instanceof net.minecraft.world.item.BlockItem) {
            placement = new BlockPlaceContext(this, hand, getItemInHand(hand), hit);
            checkBlockAccess(placement.getClickedPos());
            // Vanilla Adventure passes on the use; say why instead.
            if (!getAbilities().mayBuild && !getItemInHand(hand).canPlaceOnBlockInAdventureMode(new net.minecraft.world.level.block.state.pattern.BlockInWorld(level(), hit.getBlockPos(), false)))
                throw error("block_action_restricted: Adventure mode doesn't let you place blocks here");
            requireUnwarded(placement.getClickedPos());
            // Against a block a placed one replaces, such as air, water or grass, it goes in that block's own cell.
            if (expectedDestination != null && !placement.getClickedPos().equals(expectedDestination))
                throw error("placement_destination_changed: " + name(level().getBlockState(placement.getClickedPos())) + " at " + at(placement.getClickedPos()) + " can't be placed against: a block placed on it"
                    + " goes there instead of at " + at(expectedDestination) + ". Place against a solid block beside " + at(expectedDestination));
        }
        var oldMenu = containerMenu;
        var oldOrigin = menuOrigin;
        var oldEntity = menuEntity;
        menuOrigin = pos.immutable();
        menuEntity = null;
        setShiftKeyDown(secondaryUse);
        InteractionResult result;
        passLeads(body, this);
        try { result = gameMode.useItemOn(this, level(), getItemInHand(hand), hand, hit); }
        finally {
            passLeads(this, body);
            setShiftKeyDown(body.isShiftKeyDown());
            if (containerMenu == oldMenu) { menuOrigin = oldOrigin; menuEntity = oldEntity; }
            save();
        }
        if (showHand && Compat.swings(result)) Compat.swing(body, swingHand);
        var response = interaction(result);
        if (result == InteractionResult.FAIL && placement != null) response.addProperty("reason", placementFailure(placement));
        response.add("menu", menuSnapshot());
        return response;
    }

    JsonObject beginElytraFlight() {
        syncBody();
        if (body.isFallFlying()) throw error("already_elytra_flying");
        if (body.onGround() || body.isInWater() || body.isPassenger() || body.isSleeping()
            || body.hasEffect(net.minecraft.world.effect.MobEffects.LEVITATION)) throw error("cannot_start_elytra_flight");
        try {
            if (body.getClass().getMethod("travel", Vec3.class).getDeclaringClass() != LivingEntity.class)
                throw error("elytra_not_supported_by_mob");
        } catch (NoSuchMethodException unavailable) { throw error("elytra_not_supported_by_mob"); }
        //? if >=1.21.2 {
        if (!LivingEntity.canGlideUsing(body.getItemBySlot(EquipmentSlot.CHEST), EquipmentSlot.CHEST)) throw error("usable_elytra_required");
        //?} else
        //if (!body.getItemBySlot(EquipmentSlot.CHEST).canElytraFly(body)) throw error("usable_elytra_required");
        body.setSharedFlag(7, true);
        return status("elytra_started");
    }

    JsonObject useHeld(InteractionHand hand) {
        syncBody();
        requireIdleHands();
        var held = getItemInHand(hand);
        if (held.isEmpty()) throw error("hand_is_empty");
        if (!held.isItemEnabled(level().enabledFeatures())) throw error("item_is_disabled");
        if (Compat.onCooldown(this, held)) throw error("item_on_cooldown: your " + name(held) + " can't be used again yet"
            + (held.getItem() instanceof net.minecraft.world.item.ShieldItem ? ": an axe's hit disables a shield for 5 seconds" : "") + "; wait and use it again");
        var animation = held.getUseAnimation();
        InteractionResult result;
        // Splash and lingering potions keep a drinkable potion's animation but are thrown.
        boolean thrown = held.getItem() instanceof net.minecraft.world.item.ThrowablePotionItem;
        if (!thrown && (animation == ItemUseAnimation.EAT || animation == ItemUseAnimation.DRINK || animation == ItemUseAnimation.BLOCK)) {
            var food = /*? if >=26.3 {*/ held.get(DataComponents.FOOD) /*?} else {*/ /*held.getFoodProperties(this)*//*?}*/;
            if (food != null && mortal.getAsBoolean() && !canEat(food.canAlwaysEat())) throw error("not_hungry: only always-edible food can be eaten at full hunger");
            var denied = CommonHooks.onItemRightClick(this, hand);
            if (denied != null) return interaction(denied);
            nativeUseHand = hand;
            nativeUseOutcome = "using";
            creativeUseStack = getAbilities().instabuild ? held.copy() : ItemStack.EMPTY;
            body.startUsingItem(hand);
            if (!body.isUsingItem()) { reconcileNativeUse(); throw error("native_item_use_rejected"); }
            result = InteractionResult.CONSUME;
        } else if (held.is(Items.FIREWORK_ROCKET) && body.isFallFlying()) result = boostWithFirework(held, hand);
        else if (held.is(Items.FISHING_ROD) && fishing == null) result = castFishingRod(held, hand);
        else result = held.getItem() instanceof BoatItem boat ? useBoat(boat, hand, null)
            : gameMode.useItem(this, level(), held, hand);
        if (Compat.swings(result)) Compat.swing(body, hand);
        save();
        var response = interaction(result);
        // A bucket or bottle that filled or poured nothing says why, from what the look meets.
        if (held.getItem() instanceof net.minecraft.world.item.BucketItem bucket && !result.consumesAction()) {
            response.addProperty("status", "failed");
            response.addProperty("reason", fillFailure(bucket.content == net.minecraft.world.level.material.Fluids.EMPTY, "a bucket", "water or lava source"));
        } else if (held.is(Items.GLASS_BOTTLE) && !result.consumesAction()) {
            response.addProperty("status", "failed");
            response.addProperty("reason", fillFailure(true, "a bottle", "water source"));
        } else if (result == InteractionResult.FAIL && EnchantmentHelper.getTridentSpinAttackStrength(held, this) > 0) {
            response.addProperty("status", "failed");
            response.addProperty("reason", "a Riptide trident can't be thrown: it launches you instead, and only while you're in water or rain");
        }
        response.addProperty("usingItem", isUsingItem() || body.isUsingItem());
        return response;
    }

    // Why a bucket or bottle did nothing. It fills from a source block, or a bucket pours onto a block face, along the look and within reach.
    private String fillFailure(boolean empty, String item, String sources) {
        var hit = net.minecraft.world.item.Item.getPlayerPOVHitResult(level(), this, empty ? ClipContext.Fluid.SOURCE_ONLY : ClipContext.Fluid.NONE);
        var fluid = net.minecraft.world.item.Item.getPlayerPOVHitResult(level(), this, ClipContext.Fluid.ANY);
        String reach = String.format(java.util.Locale.ROOT, "%.1f", blockInteractionRange());
        if (empty && fluid.getType() == HitResult.Type.BLOCK && !level().getFluidState(fluid.getBlockPos()).isEmpty()
            && !level().getFluidState(fluid.getBlockPos()).isSource())
            return "the " + name(level().getBlockState(fluid.getBlockPos())) + " your look meets at " + at(fluid.getBlockPos())
                + " is flowing, and only a source block (level 0) fills " + item + ": look at a source within " + reach + " blocks";
        if (hit.getType() != HitResult.Type.BLOCK) return empty
            ? "no " + sources + " along your look within " + reach + " blocks: look at a source block in reach, then use " + item
            : "nothing to pour onto along your look within " + reach + " blocks: look at the block face where it should go";
        var pos = hit.getBlockPos();
        if (!level().mayInteract(this, pos)) return "you may not change blocks at " + at(pos);
        return empty
            ? "your look meets " + name(level().getBlockState(pos)) + " at " + at(pos) + " before any " + sources + ": look at the source block itself, with nothing solid in between"
            : "it can't be poured where your look meets " + name(level().getBlockState(pos)) + " at " + at(pos);
    }

    private InteractionResult boostWithFirework(ItemStack rocketItem, InteractionHand hand) {
        var denied = CommonHooks.onItemRightClick(this, hand);
        if (denied != null) return denied;
        var rocket = new net.minecraft.world.entity.projectile.FireworkRocketEntity(level(), rocketItem, body);
        if (!serverLevel().addFreshEntity(rocket)) {
            rocket.discard();
            throw error("firework_spawn_rejected");
        }
        var item = rocketItem.getItem();
        rocketItem.consume(1, this);
        awardStat(net.minecraft.stats.Stats.ITEM_USED.get(item));
        return InteractionResult.CONSUME;
    }

    private InteractionResult castFishingRod(ItemStack rod, InteractionHand hand) {
        var denied = CommonHooks.onItemRightClick(this, hand);
        if (denied != null) return denied;
        int lure = (int) (EnchantmentHelper.getFishingTimeReduction(serverLevel(), rod, this) * 20);
        int luck = EnchantmentHelper.getFishingLuckBonus(serverLevel(), rod, this);
        var hook = new BodyFishingHook(this, body, luck, lure);
        if (!serverLevel().addFreshEntity(hook)) { hook.discard(); throw error("fishing_spawn_rejected"); }
        level().playSound(null, body.getX(), body.getY(), body.getZ(), net.minecraft.sounds.SoundEvents.FISHING_BOBBER_THROW,
            net.minecraft.sounds.SoundSource.NEUTRAL, 0.5F, 1.0F);
        body.gameEvent(GameEvent.ITEM_INTERACT_START);
        return InteractionResult.CONSUME;
    }

    @Override
    //? if >=26.3 {
    public Either<BedSleepingProblem, Unit> startSleepInBed(AbstractBedBlock bed, BlockState state, BedRule rule, BlockPos pos) {
    //?} else
    //public Either<BedSleepingProblem, Unit> startSleepInBed(BlockPos pos) {
        syncBody();
        requireIdleHands();
        //? if <26.3
        //var state = level().getBlockState(pos);
        var problem = sleepProblem(pos, state);
        // As for a player, a bed in reach sets the spawn point even when it's too early or unsafe to sleep.
        //? if >=26.3 {
        boolean reached = problem == null || problem == BedSleepingProblem.NOT_SAFE;
        if (reached && rule.canSetSpawn(level())) setRespawnPosition(new RespawnConfig(
            net.minecraft.world.level.storage.LevelData.RespawnData.of(level().dimension(), pos, getYRot(), getXRot()), false), true);
        if (reached && !rule.canSleep(level())) problem = rule.asProblem();
        //?} else {
        /*if (problem == null || problem == BedSleepingProblem.NOT_POSSIBLE_NOW || problem == BedSleepingProblem.NOT_SAFE)
            setRespawnPosition(level().dimension(), pos, getYRot(), false, true);
        *///?}
        var result = problem == null
            ? Either.<BedSleepingProblem, Unit>right(Unit.INSTANCE)
            : Either.<BedSleepingProblem, Unit>left(problem);
        result = EventHooks.canPlayerStartSleeping(this, pos, result);
        if (result.left().isPresent()) return result;
        // A mod's sleep event cannot bypass the body ownership/movement boundary.
        requireSleepBounds(new Vec3(pos.getX() + 0.5, pos.getY() + 0.6875, pos.getZ() + 0.5));
        body.startSleeping(pos);
        return result;
    }

    private BedSleepingProblem sleepProblem(BlockPos pos, BlockState state) {
        if (body.isSleeping() || !body.isAlive() || !isBed(state, pos)) return BedSleepingProblem.OTHER_PROBLEM;
        //? if >=26.3 {
        var direction = state.getValue(AbstractBedBlock.FACING);
        //?} else {
        /*if (!level().dimensionType().natural()) return BedSleepingProblem.NOT_POSSIBLE_HERE;
        var direction = state.getBedDirection(level(), pos);
        *///?}
        var foot = pos.relative(direction.getOpposite());
        boolean inRange = false;
        for (var part : List.of(pos, foot)) {
            var delta = body.position().subtract(Vec3.atBottomCenterOf(part));
            if (Math.abs(delta.x) <= 3 && Math.abs(delta.y) <= 2 && Math.abs(delta.z) <= 3) inRange = true;
        }
        if (!inRange) return BedSleepingProblem.TOO_FAR_AWAY;
        if (!freeAt(pos.above()) || !freeAt(foot.above())) return BedSleepingProblem.OBSTRUCTED;
        //? if <26.3
        //if (level().isBrightOutside()) return BedSleepingProblem.NOT_POSSIBLE_NOW;
        if (!isCreative() && !level().getEntitiesOfClass(Monster.class,
                new AABB(Vec3.atBottomCenterOf(pos), Vec3.atBottomCenterOf(pos)).inflate(8, 5, 8),
                monster -> monster != body && monster.isPreventingPlayerRest(/*? if >=1.21.2 {*/ serverLevel(), /*?}*/ this)).isEmpty())
            return BedSleepingProblem.NOT_SAFE;
        return null;
    }

    private boolean isBed(BlockState state, BlockPos pos) {
        //? if >=26.3 {
        return state.getBlock() instanceof AbstractBedBlock;
        //?} else
        //return state.isBed(level(), pos, body);
    }

    private void requireSleepBounds(Vec3 position) {
        if (!serverLevel().hasChunkAt(BlockPos.containing(position))
            || !serverLevel().getWorldBorder().isWithinBounds(BlockPos.containing(position)))
            throw error("sleep_position_outside_world");
    }

    JsonObject wakeBody() {
        syncBody();
        if (!body.isSleeping()) throw error("already_awake");
        var pos = body.getSleepingPos().orElseThrow();
        var state = level().getBlockState(pos);
        if (isBed(state, pos)) {
            var stand = BedBlock.findStandUpPosition(body.getType(), level(), pos,
                /*? if >=26.3 {*/ state.getValue(AbstractBedBlock.FACING) /*?} else {*/ /*state.getBedDirection(level(), pos)*//*?}*/,
                body.getYRot()).orElse(Vec3.atBottomCenterOf(pos.above()).add(0, 0.1, 0));
            requireSleepBounds(stand);
        }
        body.stopSleeping();
        return status("awake");
    }

    void beginFishing() {
        syncBody();
        requireIdleHands();
        if (!(getMainHandItem().getItem() instanceof net.minecraft.world.item.FishingRodItem))
            throw error("fishing_rod_required");
        if (fishing != null && !fishing.isRemoved()) throw error("fishing_already_active");
        useHeld(InteractionHand.MAIN_HAND);
        if (fishing == null || fishing.isRemoved() || fishing.getPlayerOwner() != this)
            throw error("native_fishing_not_started");
        scriptFishing = fishing;
    }

    boolean tickFishing() {
        syncBody();
        if (scriptFishing == null || fishing != scriptFishing || scriptFishing.isRemoved())
            throw error("fishing_cancelled");
        if (!(getMainHandItem().getItem() instanceof net.minecraft.world.item.FishingRodItem))
            throw error("fishing_rod_changed");
        if (!scriptFishing.biting) return false;
        var hook = scriptFishing;
        useHeld(InteractionHand.MAIN_HAND);
        if (!hook.isRemoved()) throw error("native_fishing_not_retrieved");
        scriptFishing = null;
        return true;
    }

    void cancelFishing() {
        if (scriptFishing != null && !scriptFishing.isRemoved()) scriptFishing.discard();
        scriptFishing = null;
    }

    void beginConsume() {
        syncBody();
        var animation = getMainHandItem().getUseAnimation();
        if (animation != ItemUseAnimation.EAT && animation != ItemUseAnimation.DRINK) throw error("held_item_not_consumable");
        nativeUseOutcome = "idle";
        useHeld(InteractionHand.MAIN_HAND);
        if (!body.isUsingItem() && !nativeUseOutcome.equals("completed")) throw error("native_consumption_not_started");
    }

    String consumptionStatus() { reconcileNativeUse(); return nativeUseOutcome; }

    void nativeUseFinished(net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent.Finish event) {
        requireThread();
        if (nativeUseHand != event.getHand()) return;
        var original = event.getItem();
        var food = /*? if >=26.3 {*/ original.get(DataComponents.FOOD) /*?} else {*/ /*original.getFoodProperties(this)*//*?}*/;
        if (food != null && mortal.getAsBoolean()) getFoodData().eat(food);
        // Vanilla applies these effects to mobs but reserves consumption/remainders
        // for players. Use its inventory helper after the body received the effects.
        net.minecraft.world.item.Item remainder = original.is(Items.POTION) || original.is(Items.HONEY_BOTTLE)
            ? Items.GLASS_BOTTLE : original.is(Items.MILK_BUCKET) ? Items.BUCKET : null;
        if (remainder != null && !getAbilities().instabuild) {
            event.setResultStack(net.minecraft.world.item.ItemUtils.createFilledResult(
                original.copy(), this, new ItemStack(remainder), false));
        }
        nativeUseOutcome = "completed";
    }

    private void reconcileNativeUse() {
        if (nativeUseHand == null) return;
        var stack = body.getItemInHand(nativeUseHand);
        if (!body.isUsingItem() && nativeUseOutcome.equals("completed") && !creativeUseStack.isEmpty()) {
            stack = creativeUseStack.copy();
            body.setItemInHand(nativeUseHand, stack);
        }
        setItemInHand(nativeUseHand, stack.copy());
        if (!body.isUsingItem()) {
            if (!nativeUseOutcome.equals("completed")) nativeUseOutcome = "interrupted";
            nativeUseHand = null;
            creativeUseStack = ItemStack.EMPTY;
        }
    }

    void cancelUse() {
        cancelFishing();
        if (fishing != null && !fishing.isRemoved()) fishing.discard();
        editedSign = null;
        requireThread();
        if (nativeUseHand != null) body.stopUsingItem();
        reconcileNativeUse();
        stopUsingItem();
    }

    JsonObject swingBody(InteractionHand hand) {
        syncBody();
        Compat.swing(body, hand);
        return status("swung");
    }

    JsonObject attackTarget(Entity target, boolean swing) {
        syncBody();
        requireIdleHands();
        // What can never work goes first, so no one tries to get closer for nothing.
        if (!target.isAttackable()) throw error("entity_not_attackable");
        // A swing reaches as far as a player's, whatever the body's size, and out of reach it misses without stopping the script.
        boolean inReach = canReach(target);
        // Use the actual body as attacker: retaliation, enchantments, health and
        // species attack effects must not belong to the invisible hands player.
        long now = level().getGameTime();
        boolean damaged = false;
        String outcome = inReach ? "cooldown" : "missed_out_of_reach";
        if (inReach && target instanceof net.minecraft.world.entity.decoration.ArmorStand) {
            // An armor stand counts only a player's own hits, and breaks to two within a quarter second, which a
            // player can click whatever the weapon's recharge.
            if (CommonHooks.onPlayerAttackTarget(this, target)) {
                damaged = hurt(target, damageSources().playerAttack(this), 1);
                outcome = damaged ? "hit" : "no_damage";
            } else outcome = "denied";
        } else if (inReach && now >= nextMeleeAttackTick) {
            // As often as the held item lets a player hit at full strength: a sword every 12.5 ticks, an axe every 20 or more.
            nextMeleeAttackTick = now + Math.max(1, Math.round(getCurrentItemAttackStrengthDelay()));
            if (CommonHooks.onPlayerAttackTarget(this, target)) {
                // Credited as a player's hit, as Minecraft does for 100 ticks: only a player's kill drops blaze rods,
                // other player-only loot and experience. Set first, since this hit may be the kill.
                if (target instanceof LivingEntity living) Compat.hurtBy(living, this, 100);
                // A creeper's own melee does nothing, so its body lands the hit every other mob does.
                try { damaged = body instanceof net.minecraft.world.entity.monster.Creeper ? plainHit(target) : body.doHurtTarget(/*? if >=1.21.2 {*/ serverLevel(), /*?}*/ target); }
                finally { save(); }
                if (damaged) { causeFoodExhaustion(0.1F); sweep(target); } // As a player's attack does.
                outcome = damaged ? "hit" : "no_damage";
            } else outcome = "denied";
        }
        if (swing) Compat.swing(body, InteractionHand.MAIN_HAND);
        var result = status(outcome);
        result.addProperty("damaged", damaged);
        result.addProperty("target", target.getStringUUID());
        // Ticks until the next swing can land.
        result.addProperty("recharge", Math.max(0, nextMeleeAttackTick - now));
        return result;
    }

    /**
     * A sword's sweep, as Player.attack does it: standing on the ground, not sprinting, it also hits the creatures
     * around the target, with Sweeping Edge adding to the damage.
     */
    private void sweep(Entity target) {
        //? if >=1.21.11 {
        boolean still = body.getKnownMovement().horizontalDistanceSqr() < net.minecraft.util.Mth.square(getSpeed() * 2.5);
        //?} else
        //boolean still = body.walkDist - body.walkDistO < getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        var weapon = getMainHandItem();
        boolean sweeps = body.onGround() && !body.isSprinting() && still && weapon.canPerformAction(net.neoforged.neoforge.common.ItemAbilities.SWORD_SWEEP);
        if (!CommonHooks.fireSweepAttack(this, target, sweeps).isSweeping()) return;
        float damage = 1 + (float) (getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.SWEEPING_DAMAGE_RATIO)
            * body.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE));
        var source = body.damageSources().mobAttack(body);
        double reach = net.minecraft.util.Mth.square(entityInteractionRange());
        float yaw = body.getYRot() * (float) (Math.PI / 180);
        for (var living : level().getEntitiesOfClass(LivingEntity.class, weapon.getSweepHitBox(this, target))) {
            if (living == body || living == this || living == target || body.isAlliedTo(living) || body.distanceToSqr(living) >= reach
                || living instanceof net.minecraft.world.entity.decoration.ArmorStand stand && stand.isMarker()) continue;
            Compat.hurtBy(living, this, 100);
            float dealt = getEnchantedDamage(living, damage, source);
            //? if >=1.21.2 {
            living.knockback(0.4F, net.minecraft.util.Mth.sin(yaw), -net.minecraft.util.Mth.cos(yaw), source, dealt);
            //?} else
            //living.knockback(0.4F, net.minecraft.util.Mth.sin(yaw), -net.minecraft.util.Mth.cos(yaw));
            if (hurt(living, source, dealt)) EnchantmentHelper.doPostAttackEffects(serverLevel(), living, source);
        }
        level().playSound(null, body.getX(), body.getY(), body.getZ(), net.minecraft.sounds.SoundEvents.PLAYER_ATTACK_SWEEP, body.getSoundSource(), 1, 1);
        //? if >=1.21.11 {
        double dx = -net.minecraft.util.Mth.sin(getYRot() * (float) (Math.PI / 180)), dz = net.minecraft.util.Mth.cos(getYRot() * (float) (Math.PI / 180));
        serverLevel().sendParticles(net.minecraft.core.particles.ParticleTypes.SWEEP_ATTACK, getX() + dx, getY(0.5), getZ() + dz, 0, dx, 0.0, dz, 0.0);
        //?} else
        //sweepAttack();
    }

    private boolean plainHit(Entity target) {
        var source = body.damageSources().mobAttack(body);
        float damage = EnchantmentHelper.modifyDamage(serverLevel(), body.getWeaponItem(), target, source,
            (float) body.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE));
        if (!hurt(target, source, damage)) return false;
        EnchantmentHelper.doPostAttackEffects(serverLevel(), target, source);
        body.setLastHurtMob(target);
        return true;
    }

    JsonObject releaseHeld() {
        syncBody();
        if (nativeUseHand != null) { body.releaseUsingItem(); reconcileNativeUse(); }
        else releaseUsingItem();
        save();
        return status("released");
    }

    JsonObject placeEntity(BlockPos pos, Direction face, Vec3 cursor, InteractionHand hand,
                           InteractionHand swingHand, boolean showHand) {
        syncBody();
        requireIdleHands();
        var item = getItemInHand(hand).getItem();
        if (!(item instanceof BoatItem || item instanceof ArmorStandItem || item instanceof EndCrystalItem || item instanceof SpawnEggItem
            || item instanceof MinecartItem || item instanceof HangingEntityItem))
            throw error("item_does_not_place_supported_entity");
        checkBlockAccess(pos);
        if (!isWithinBlockInteractionRange(pos, 0)) throw error("block_out_of_reach");
        var bounds = new AABB(pos).inflate(8);
        var before = new HashSet<UUID>();
        for (var entity : serverLevel().getEntities((Entity) null, bounds)) before.add(entity.getUUID());
        if (before.size() > 1024) throw error("entity_placement_observation_limit");
        // Boats use their own native fluid ray trace; the other items use the
        // native block interaction, sneaking so a frame or stand goes on a chest
        // rather than opening it. Both run wholly within this server tick.
        JsonObject result;
        if (item instanceof BoatItem boat) {
            try { result = interaction(useBoat(boat, hand, pos)); }
            finally { save(); }
        } else if (item instanceof SpawnEggItem && level().getBlockState(pos).getBlock() instanceof LiquidBlock) {
            // An egg aimed at water or lava spawns in the source the look meets, as SpawnEggItem.use does for a player.
            var hit = net.minecraft.world.item.Item.getPlayerPOVHitResult(level(), this, ClipContext.Fluid.SOURCE_ONLY);
            if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(pos)) throw error("placement_target_changed: your look meets "
                + (hit.getType() == HitResult.Type.BLOCK ? name(level().getBlockState(hit.getBlockPos())) + " at " + at(hit.getBlockPos()) : "nothing in reach")
                + " first" + (level().getFluidState(pos).isSource() ? "" : "; an egg goes into a source block, not flowing water or lava"));
            try {
                var used = gameMode.useItem(this, level(), getItemInHand(hand), hand);
                if (Compat.swings(used)) Compat.swing(body, swingHand);
                result = interaction(used);
            } finally { save(); }
        } else result = useBlock(pos, face, true, cursor, hand, null, swingHand, showHand);
        var spawned = new JsonArray();
        for (var entity : serverLevel().getEntities((Entity) null, bounds)) {
            if (!before.contains(entity.getUUID())) spawned.add(entity.getStringUUID());
        }
        result.add("spawnedEntities", spawned);
        return result;
    }

    // Placing toward an expected block says why it didn't: a script can't see the ray. A plain use that meets
    // nothing does nothing, as for a player.
    private InteractionResult useBoat(BoatItem item, InteractionHand hand, BlockPos expected) {
        var stack = getItemInHand(hand);
        if (!stack.isItemEnabled(level().enabledFeatures())) throw error("item_is_disabled");
        if (Compat.onCooldown(this, stack)) return missed(expected, "item_on_cooldown");
        var denied = CommonHooks.onItemRightClick(this, hand);
        if (denied != null) return denied;
        var eye = getEyePosition();
        var hit = level().clip(new ClipContext(eye, eye.add(getViewVector(1).scale(blockInteractionRange())),
            ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, body));
        if (hit.getType() != HitResult.Type.BLOCK) return missed(expected, "boat_target_out_of_reach: your look meets no block or water within reach; come closer");
        checkBlockAccess(hit.getBlockPos());
        if (expected != null && !expected.equals(hit.getBlockPos())) throw error("placement_target_changed: your look meets "
            + BuiltInRegistries.BLOCK.getKey(level().getBlockState(hit.getBlockPos()).getBlock()).getPath() + " at " + at(hit.getBlockPos()) + " first");
        // BoatItem's player ray sees our visible body at the same eye position.
        // Exclude that body, preserving all other native occlusion/collision checks.
        for (var entity : level().getEntities(body, body.getBoundingBox().expandTowards(getViewVector(1).scale(5)).inflate(1))) {
            if (!entity.isSpectator() && entity.isPickable() && entity.getBoundingBox().inflate(entity.getPickRadius()).contains(eye))
                return missed(expected, "entity_in_the_way: " + entity.getName().getString() + " is in front of your eyes");
        }
        var boat = item.getBoat(level(), hit, stack, this);
        //? if >=1.21.2 {
        if (boat == null) return InteractionResult.FAIL;
        //?} else
        //boat.setVariant(item.type);
        boat.setYRot(getYRot());
        if (!level().noCollision(boat, boat.getBoundingBox())) {
            var blocker = level().getEntities(boat, boat.getBoundingBox(), boat::canCollideWith).stream().findFirst();
            throw error("boat_obstructed: no room for it at " + at(BlockPos.containing(boat.position()))
                + blocker.map(entity -> ", " + entity.getName().getString() + " is in the way").orElse(", a block is in the way"));
        }
        if (!serverLevel().addFreshEntity(boat)) throw error("boat_spawn_rejected");
        level().gameEvent(body, GameEvent.ENTITY_PLACE, hit.getLocation());
        stack.consume(1, this);
        return InteractionResult.CONSUME;
    }

    private static InteractionResult missed(BlockPos expected, String why) {
        if (expected != null) throw error(why);
        return InteractionResult.PASS;
    }

    private static String at(BlockPos pos) { return pos.getX() + "," + pos.getY() + "," + pos.getZ(); }

    /**
     * The point on this face of what a look at the block meets, its outline or the surface of its fluid, nearest the
     * wanted point. A look at a block's cube can pass over a lower surface, such as water's, and meet the next block.
     */
    Vec3 facePoint(BlockPos pos, Direction face, Vec3 wanted) {
        var state = level().getBlockState(pos);
        var shape = net.minecraft.world.phys.shapes.Shapes.or(state.getShape(level(), pos), state.getFluidState().getShape(level(), pos));
        var normal = Vec3.atLowerCornerOf(face.getUnitVec3i());
        var hit = shape.isEmpty() ? null : shape.clip(wanted.add(normal), wanted.subtract(normal), pos);
        return hit == null ? wanted : hit.getLocation();
    }

    /**
     * Where to aim to place an entity against this face: the point of the face, or of its fluid's surface, nearest the
     * eyes that is in reach and in view, or null if none is. A pool's rim can hide the near edge of its water.
     */
    Vec3 entityAim(BlockPos pos, Direction face) {
        syncBody();
        return aimFrom(getEyePosition(), pos, face, blockInteractionRange());
    }

    private Vec3 aimFrom(Vec3 eye, BlockPos pos, Direction face, double reach) {
        var state = level().getBlockState(pos);
        var shape = net.minecraft.world.phys.shapes.Shapes.or(state.getShape(level(), pos), state.getFluidState().getShape(level(), pos));
        Vec3 best = null;
        for (var box : shape.toAabbs()) for (int i = 0; i < 5; i++) for (int j = 0; j < 5; j++) {
            double u = .1 + .2 * i, v = .1 + .2 * j;
            double x = net.minecraft.util.Mth.lerp(u, box.minX, box.maxX), y = net.minecraft.util.Mth.lerp(v, box.minY, box.maxY);
            double z = net.minecraft.util.Mth.lerp(face.getAxis() == Direction.Axis.X ? u : v, box.minZ, box.maxZ);
            var local = switch (face) {
                case WEST -> new Vec3(box.minX, y, z);
                case EAST -> new Vec3(box.maxX, y, z);
                case DOWN -> new Vec3(x, box.minY, z);
                case UP -> new Vec3(x, box.maxY, z);
                case NORTH -> new Vec3(x, y, box.minZ);
                case SOUTH -> new Vec3(x, y, box.maxZ);
            };
            var point = Vec3.atLowerCornerOf(pos).add(local);
            if (eye.distanceTo(point) > reach || !loadedLine(eye, point)) continue;
            // The look must meet this block or its fluid first, as the item's own ray will.
            var hit = level().clip(new ClipContext(eye, point.add(point.subtract(eye).normalize().scale(0.01)),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, body));
            if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(pos)) continue;
            if (best == null || eye.distanceToSqr(point) < eye.distanceToSqr(best)) best = point;
        }
        return best;
    }

    /**
     * The body holds the agent's leads, since it is the entity the world knows: what a leashed creature follows, what
     * `on leasher` finds and what a saved world names. Vanilla's lead clicks (tying to a fence, untying) look for the
     * player, so the hands hold them for the length of one.
     */
    private void passLeads(Entity from, Entity to) {
        for (var leashed : level().getEntitiesOfClass(Entity.class, body.getBoundingBox().inflate(16),
            entity -> entity instanceof net.minecraft.world.entity.Leashable leashable && leashable.getLeashHolder() == from))
            ((net.minecraft.world.entity.Leashable) leashed).getLeashData().setLeashHolder(to);
    }

    JsonObject interact(Entity target, Vec3 localHit) {
        syncBody();
        requireIdleHands();
        if (!canReach(target)) throw error(unreachable(target));
        var oldMenu = containerMenu;
        var oldOrigin = menuOrigin;
        var oldEntity = menuEntity;
        menuOrigin = null;
        menuEntity = target;
        InteractionResult result;
        passLeads(body, this);
        try {
            // As a player's click, at a point on the creature (which an armor stand answers to): by default where the
            // line from the eyes to its middle meets it.
            var box = target.getBoundingBox();
            Vec3 at;
            if (localHit == null) at = box.clip(getEyePosition(), box.getCenter()).orElse(box.getCenter()).subtract(target.position());
            else {
                if (!Double.isFinite(localHit.x) || !Double.isFinite(localHit.y) || !Double.isFinite(localHit.z))
                    throw error("invalid_entity_hit");
                var hit = target.position().add(localHit);
                if (!box.inflate(0.001).contains(hit) || !clearLine(hit)) throw error("entity_hit_outside_target_or_obstructed");
                at = localHit;
            }
            //? if >=26.1 {
            result = interactOn(target, InteractionHand.MAIN_HAND, at);
            //?} else {
            /*result = CommonHooks.onInteractEntityAt(this, target, at, InteractionHand.MAIN_HAND);
            if (result == null) result = target.interactAt(this, at, InteractionHand.MAIN_HAND);
            // Then the creature as a whole, as a player's click goes on to when the point took nothing.
            if (!result.consumesAction()) result = interactOn(target, InteractionHand.MAIN_HAND);
            *///?}
        }
        finally {
            passLeads(this, body);
            if (containerMenu == oldMenu) { menuOrigin = oldOrigin; menuEntity = oldEntity; }
            save();
        }
        if (Compat.swings(result)) Compat.swing(body, InteractionHand.MAIN_HAND);
        var response = interaction(result);
        response.add("menu", menuSnapshot());
        return response;
    }

    @Override
    public boolean startRiding(Entity vehicle, boolean force /*? if >=1.21.9 {*/, boolean sendEventAndTriggers /*?}*/) {
        // FakePlayer refuses riding; the native interaction mounts our visible body. At once after it got off or was
        // thrown, as a player can: other mobs wait three seconds.
        if (body == null) return false;
        body.boardingCooldown = 0;
        return body.startRiding(vehicle, force /*? if >=1.21.9 {*/, sendEventAndTriggers /*?}*/);
    }

    @Override
    public void openTextEdit(net.minecraft.world.level.block.entity.SignBlockEntity sign, /*? if >=26.3 {*/ SignTextSlot side /*?} else {*/ /*boolean front*//*?}*/) {
        // Sign ticks cannot find an unlisted FakePlayer; retain the native grant locally.
        editedSign = sign;
        signEditorSequence++;
        signEditorExpires = level().getGameTime() + 1200;
    }

    JsonObject updateSign(BlockPos position, boolean front, List<String> lines) {
        syncBody();
        requireIdleHands();
        checkBlockAccess(position);
        requireUnwarded(position);
        if (!isWithinBlockInteractionRange(position, 0)) throw error("sign_out_of_reach");
        if (!(level().getBlockEntity(position) instanceof net.minecraft.world.level.block.entity.SignBlockEntity sign))
            throw error("target_not_sign");
        var editor = sign.getPlayerWhoMayEdit();
        if (sign.isWaxed() || editedSign != sign || level().getGameTime() > signEditorExpires
            || editor != null && !getUUID().equals(editor)) throw error("sign_not_editable");
        if (getTextFilter() != net.minecraft.server.network.TextFilter.DUMMY) throw error("sign_text_filter_unavailable");
        sign.setAllowedPlayerEditor(getUUID());
        editedSign = null;
        //? if >=26.3 {
        var side = front ? SignTextSlot.FRONT : SignTextSlot.BACK;
        //?} else
        //boolean side = front;
        sign.updateSignText(this, side, lines.stream().map(net.minecraft.server.network.FilteredText::passThrough).toList());
        for (int i = 0; i < 4; i++)
            if (!sign.getText(side)./*? if >=26.3 {*/ getMessages(false).get(i) /*?} else {*/ /*getMessage(i, false)*//*?}*/
                .getString().equals(lines.get(i))) throw error("sign_update_failed");
        return status("sign_updated");
    }

    JsonObject dismountBody() {
        syncBody();
        if (!body.isPassenger()) throw error("not_mounted");
        body.stopRiding();
        return status("dismounted");
    }

    void selectHotbar(int slot) {
        syncBody();
        if (slot < 0 || slot > 8) throw error("invalid_hotbar_slot");
        if (Compat.selectedSlot(getInventory()) != slot && (getUsedItemHand() == InteractionHand.MAIN_HAND || nativeUseHand == InteractionHand.MAIN_HAND)) cancelUse();
        Compat.select(getInventory(), slot);
        save();
    }

    JsonObject equip(int inventorySlot, String equipmentSlot) {
        syncBody();
        requireIdleHands();
        if (inventorySlot < 0 || inventorySlot > 40) throw error("invalid_inventory_slot");
        if (containerMenu != inventoryMenu) throw error("close_container_before_equipping");
        if (!inventoryMenu.getCarried().isEmpty()) throw error("put_down_menu_cursor_before_equipping");
        int target = switch (equipmentSlot) {
            case "mainhand" -> Compat.selectedSlot(getInventory());
            case "offhand" -> 40;
            case "feet" -> 36;
            case "legs" -> 37;
            case "chest" -> 38;
            case "head" -> 39;
            default -> throw error("invalid_equipment_slot");
        };
        if (inventorySlot != target) {
            int sourceMenu = inventoryMenuSlot(inventorySlot);
            int targetMenu = inventoryMenuSlot(target);
            var source = inventoryMenu.getSlot(sourceMenu);
            var destination = inventoryMenu.getSlot(targetMenu);
            if (!source.mayPickup(this) || !destination.mayPickup(this)
                || !destination.mayPlace(source.getItem()) || !source.mayPlace(destination.getItem())) {
                throw error("equipment_swap_not_allowed");
            }
            // SWAP uses native armor/offhand slot restrictions and preserves the displaced item.
            if (target < 9 || target == 40) inventoryMenu.clicked(sourceMenu, target, ContainerInput.SWAP, this);
            else {
                inventoryMenu.clicked(sourceMenu, 0, ContainerInput.PICKUP, this);
                inventoryMenu.clicked(targetMenu, 0, ContainerInput.PICKUP, this);
                inventoryMenu.clicked(sourceMenu, 0, ContainerInput.PICKUP, this);
            }
        }
        save();
        return snapshot();
    }

    JsonObject creativeSlot(int menuId, long generation, int slot, JsonObject item) {
        checkMenuAction(menuId, generation);
        if (!isCreative()) throw error("creative_mode_required");
        if (slot < 1 || slot > 45) throw error("invalid_creative_inventory_slot");
        var items = new ScriptItems(serverLevel());
        var stack = items.read(item);
        if (!stack.isEmpty()) {
            if (!stack.isItemEnabled(level().enabledFeatures())) throw error("item_is_disabled");
            if (stack.getCount() < 1 || stack.getCount() > stack.getMaxStackSize()) throw error("invalid_item_count");
            //? if <26.3 {
            /*// Match native creative block-entity copying in loaded chunks.
            var data = stack.getOrDefault(DataComponents.BLOCK_ENTITY_DATA, net.minecraft.world.item.component.CustomData.EMPTY);
            if (data.contains("x") && data.contains("y") && data.contains("z")) {
                var pos = net.minecraft.world.level.block.entity.BlockEntity.getPosFromTag(data.getUnsafe());
                if (level().isLoaded(pos)) {
                    var entity = level().getBlockEntity(pos);
                    if (entity != null) entity.saveToItem(stack, registryAccess());
                }
            }
            *///?}
            if (ItemStack.CODEC.encodeStart(registryAccess().createSerializationContext(NbtOps.INSTANCE), stack).error().isPresent())
                throw error("invalid_creative_item_components");
            // Validates final native serialization before touching the slot. A double chest of items this size still fits
            // the one packet that shows it to another player, which would otherwise disconnect them.
            if (items.networkBytes(stack) > 128 * 1024)
                throw error("creative_item_exceeds_128_KiB: a chest of items this big would disconnect other players who open it, so give it less data");
        }
        inventoryMenu.getSlot(slot).setByPlayer(stack);
        getInventory().setChanged();
        inventoryMenu.broadcastChanges();
        if (containerMenu != inventoryMenu) containerMenu.broadcastChanges();
        save();
        return snapshot();
    }

    JsonObject creativeItem(String item, int count) {
        syncBody();
        requireIdleHands();
        if (!isCreative()) throw error("creative_mode_required");
        var id = Identifier.tryParse(item);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) throw error("unknown_item");
        var stack = new ItemStack(BuiltInRegistries.ITEM.getOptional(id).orElseThrow(), count);
        if (count < 1 || count > stack.getMaxStackSize() || stack.isEmpty()) throw error("invalid_item_count");
        if (!stack.isItemEnabled(level().enabledFeatures())) throw error("item_is_disabled");
        if (!getMainHandItem().isEmpty()) {
            int free = getInventory().getFreeSlot();
            if (free < 0) throw error("inventory_full_cannot_preserve_held_item");
            getInventory().setItem(free, getMainHandItem());
        }
        setItemInHand(InteractionHand.MAIN_HAND, stack);
        save();
        return snapshot();
    }

    @Override public void take(Entity item, int count) {
        requireThread();
        // The client knows the visible body, not this inventory's fake player.
        forwardedTakes++;
        try { body.take(item, count); }
        finally { forwardedTakes--; }
        containerMenu.broadcastChanges();
    }

    void pickupNearby() {
        syncBody();
        var bounds = body.getBoundingBox().inflate(1.0, 0.5, 1.0);
        boolean collected = false;
        // Mid-move, with a stack on the cursor, a drop could take the slot that stack is going back to.
        if (containerMenu.getCarried().isEmpty()) for (var item : serverLevel().getEntitiesOfClass(ItemEntity.class, bounds)) {
            int before = item.getItem().getCount();
            item.playerTouch(this);
            collected |= item.isRemoved() || item.getItem().getCount() < before;
        }
        // Arrows and tridents stuck in the ground, and a Loyalty trident come back to its thrower.
        if (containerMenu.getCarried().isEmpty()) for (var arrow : serverLevel().getEntitiesOfClass(net.minecraft.world.entity.projectile.arrow.AbstractArrow.class, bounds)) {
            arrow.playerTouch(this);
            collected |= arrow.isRemoved();
        }
        // The visible Mob has no player XP pickup. Native touch owns the delay,
        // Mending, experience events and orb consumption for its hands.
        if (takeXpDelay == 0) for (var orb : serverLevel().getEntitiesOfClass(ExperienceOrb.class, bounds)) {
            orb.playerTouch(this);
            if (takeXpDelay > 0) { collected = true; break; }
        }
        if (collected) save();
    }

    JsonObject pickup(double radius) {
        syncBody();
        if (!Double.isFinite(radius) || radius <= 0 || radius > 2) throw error("pickup_radius_must_be_within_2");
        int count = 0;
        for (var item : serverLevel().getEntitiesOfClass(ItemEntity.class, body.getBoundingBox().inflate(radius))) {
            if (body.getBoundingBox().distanceToSqr(item.position()) > radius * radius || !clearLine(item.position())) continue;
            int before = item.getItem().getCount();
            item.playerTouch(this);
            count += item.isRemoved() ? before : Math.max(0, before - item.getItem().getCount());
        }
        save();
        var result = status("completed");
        result.addProperty("pickedUp", count);
        return result;
    }

    @Override public OptionalInt openMenu(MenuProvider provider/*? if <26.4 {*//*, Consumer<RegistryFriendlyByteBuf> ignoredClientData*//*?}*/) {
        requireThread();
        if (provider == null) return OptionalInt.empty();
        // useBlock/interact already recorded the new provider's reach origin.
        var origin = menuOrigin;
        var entity = menuEntity;
        if (containerMenu != inventoryMenu) closeContainer();
        nextMenuId = nextMenuId % 100 + 1;
        var menu = provider.createMenu(nextMenuId, getInventory(), this);
        if (menu == null) return OptionalInt.empty();
        containerMenu = menu;
        menuOrigin = origin;
        menuEntity = entity;
        observeMenu(provider.getDisplayName());
        NeoForge.EVENT_BUS.post(new PlayerContainerEvent.Open(this, menu));
        return OptionalInt.of(nextMenuId);
    }

    @Override public void openHorseInventory(AbstractHorse horse, Container inventory) {
        requireThread();
        requireIdleHands();
        if (isSpectator() || !canReach(horse)) throw error("horse_inventory_not_accessible");
        // AbstractHorse already applied native tame/age/interaction conditions.
        // FakePlayer's implementation is a no-op; construct the same real menu
        // as ServerPlayer, without a network screen or another player entity.
        if (containerMenu != inventoryMenu) closeContainer();
        nextMenuId = nextMenuId % 100 + 1;
        containerMenu = new HorseInventoryMenu(nextMenuId, getInventory(), inventory, horse, horse.getInventoryColumns());
        menuOrigin = null;
        menuEntity = horse;
        observeMenu(horse.getDisplayName());
        NeoForge.EVENT_BUS.post(new PlayerContainerEvent.Open(this, containerMenu));
    }

    //? if >=26.3 {
    @Override public void openNautilusInventory(net.minecraft.world.entity.animal.nautilus.AbstractNautilus nautilus, Container inventory) {
        requireThread();
        requireIdleHands();
        if (isSpectator() || !canReach(nautilus)) throw error("horse_inventory_not_accessible");
        // As openHorseInventory: the real menu, without a network screen.
        if (containerMenu != inventoryMenu) closeContainer();
        nextMenuId = nextMenuId % 100 + 1;
        containerMenu = new net.minecraft.world.inventory.NautilusInventoryMenu(nextMenuId, getInventory(), inventory, nautilus, nautilus.getInventoryColumns());
        menuOrigin = null;
        menuEntity = nautilus;
        observeMenu(nautilus.getDisplayName());
        NeoForge.EVENT_BUS.post(new PlayerContainerEvent.Open(this, containerMenu));
    }
    //?}

    private String menuType() {
        if (containerMenu == inventoryMenu) return "minecraft:inventory";
        // A mount's menu deliberately has no MenuType registry entry. mineflayer calls every one a HorseWindow.
        //? if >=26.3 {
        if (containerMenu instanceof net.minecraft.world.inventory.AbstractMountInventoryMenu) return "HorseWindow";
        //?} else
        //if (containerMenu instanceof HorseInventoryMenu) return "HorseWindow";
        return BuiltInRegistries.MENU.getKey(containerMenu.getType()).toString();
    }

    @Override public void doCloseContainer() {
        requireThread();
        super.doCloseContainer();
        menuOrigin = null;
        menuEntity = null;
        // Closing inventory is also a boundary: removed() returns its cursor/grid.
        observeMenu(getInventory().getDisplayName());
    }

    @Override public void sendMerchantOffers(int id, MerchantOffers offers, int level, int xp,
                                             boolean showProgressBar, boolean canRestock) {
        requireThread();
        if (containerMenu.containerId != id || !(containerMenu instanceof MerchantMenu merchant)) return;
        ensureObservedMenu();
        // Vanilla only sends these fields to the client; this FakePlayer has none.
        merchant.setMerchantLevel(level);
        merchant.setShowProgressBar(showProgressBar);
        merchant.setCanRestock(canRestock);
        merchantMetadataKnown = true;
    }

    private void observeMenu(Component title) {
        requireThread();
        observedMenu = containerMenu;
        menuGeneration = Math.incrementExact(menuGeneration);
        menuTitle = title == null ? null : title.copy();
        merchantMetadataKnown = false;
        selectedTrade = 0; // MerchantContainer's initial selection hint.
        menuProperties = new int[0];
        // Only menus belonging to this FakePlayer reach here. Initial data includes zeros.
        containerMenu.setSynchronizer(new ContainerSynchronizer() {
            @Override public void sendInitialData(AbstractContainerMenu menu, /*? if >=1.21.5 {*/ List<ItemStack> /*?} else {*/ /*net.minecraft.core.NonNullList<ItemStack>*//*?}*/ slots,
                                                  ItemStack carried, int[] data) {
                requireThread();
                if (menu == observedMenu) menuProperties = data.clone();
            }
            @Override public void sendSlotChange(AbstractContainerMenu menu, int slot, ItemStack stack) {}
            @Override public void sendCarriedChange(AbstractContainerMenu menu, ItemStack stack) {}
            @Override public void sendDataChange(AbstractContainerMenu menu, int index, int value) {
                requireThread();
                if (menu == observedMenu) menuProperties[index] = value;
            }
            //? if >=1.21.5 {
            // Nothing is sent, so nothing needs comparing with what was.
            @Override public net.minecraft.world.inventory.RemoteSlot createSlot() { return net.minecraft.world.inventory.RemoteSlot.PLACEHOLDER; }
            //?}
        });
    }

    private void ensureObservedMenu() {
        requireThread();
        if (observedMenu != containerMenu)
            observeMenu(containerMenu == inventoryMenu ? getInventory().getDisplayName() : null);
    }

    private void checkMenu(int expectedMenuId, long expectedGeneration) {
        syncBody();
        ensureObservedMenu();
        if (containerMenu.containerId != expectedMenuId || menuGeneration != expectedGeneration)
            throw error("menu_changed");
    }

    private void checkMenuAction(int expectedMenuId, long expectedGeneration) {
        checkMenu(expectedMenuId, expectedGeneration);
        requireIdleHands();
        if (isSpectator()) throw error("menu_action_not_permitted");
        if (!validMenu()) { closeContainer(); save(); throw error("menu_no_longer_valid"); }
    }

    JsonObject clickMenu(int expectedMenuId, int slot, int button, ContainerInput click) {
        ensureObservedMenu();
        return clickMenu(expectedMenuId, menuGeneration, slot, button, click);
    }

    JsonObject clickMenu(int expectedMenuId, long expectedGeneration, int slot, int button, ContainerInput click) {
        checkMenuAction(expectedMenuId, expectedGeneration);
        if (click == null) throw error("unsupported_menu_click");
        boolean outside = slot == -999 && click == ContainerInput.PICKUP && (button == 0 || button == 1);
        if (!outside && (slot < 0 || slot >= containerMenu.slots.size())) throw error("invalid_menu_slot");
        boolean valid = switch (click) {
            case PICKUP, QUICK_MOVE, THROW -> button == 0 || button == 1;
            case SWAP -> button >= 0 && button < 9 || button == 40;
            case CLONE -> isCreative() && button == 2;
            default -> false;
        };
        if (!valid) throw error("unsupported_menu_click");
        containerMenu.clicked(slot, button, click, this);
        containerMenu.broadcastChanges();
        save();
        return menuSnapshot();
    }

    JsonObject closeMenu() {
        ensureObservedMenu();
        return closeMenu(containerMenu.containerId, menuGeneration);
    }

    JsonObject closeMenu(int expectedMenuId, long expectedGeneration) {
        checkMenu(expectedMenuId, expectedGeneration);
        closeContainer();
        containerMenu.broadcastChanges();
        save();
        return menuSnapshot();
    }

    JsonObject menuButton(int expectedMenuId, long expectedGeneration, int button) {
        checkMenuAction(expectedMenuId, expectedGeneration);
        if (button < 0 || containerMenu instanceof StonecutterMenu stonecutter
            && button >= /*? if >=1.21.2 {*/ stonecutter.getVisibleRecipes().size() /*?} else {*/ /*stonecutter.getNumRecipes()*//*?}*/)
            throw error("invalid_menu_button");
        boolean accepted = containerMenu.clickMenuButton(this, button);
        containerMenu.broadcastChanges();
        save();
        if (!accepted) throw error("menu_button_rejected");
        return menuSnapshot();
    }

    JsonObject renameAnvil(int expectedMenuId, long expectedGeneration, String name) {
        checkMenuAction(expectedMenuId, expectedGeneration);
        if (!(containerMenu instanceof AnvilMenu anvil)) throw error("not_an_anvil_menu");
        if (name == null || name.length() > 32767 || StringUtil.filterText(name).length() > 50)
            throw error("invalid_anvil_name");
        // false also means an unchanged valid name, which is a successful no-op.
        boolean changed = anvil.setItemName(name);
        containerMenu.broadcastChanges();
        save();
        var result = menuSnapshot();
        result.addProperty("nameChanged", changed);
        return result;
    }

    JsonObject selectTrade(int expectedMenuId, long expectedGeneration, int index) {
        checkMenuAction(expectedMenuId, expectedGeneration);
        if (!(containerMenu instanceof MerchantMenu merchant)) throw error("not_a_merchant_menu");
        if (index < 0 || index >= merchant.getOffers().size()) throw error("invalid_trade_index");
        merchant.setSelectionHint(index);
        selectedTrade = index;
        merchant.tryMoveItems(index);
        containerMenu.broadcastChanges();
        save();
        return menuSnapshot();
    }

    JsonObject setCommandBlock(BlockPos pos, int expectedStateId, String command, int mode, boolean trackOutput,
                               boolean conditional, boolean automatic, boolean operatorPermission) {
        syncBody();
        requireIdleHands();
        if (!mode().commands
            || !isCreative() || !operatorPermission) throw error("command_block_edit_not_permitted");
        if (!/*? if >=1.21.11 {*/ serverLevel() /*?} else {*/ /*getServer()*//*?}*/.isCommandBlockEnabled()) throw error("command_blocks_disabled");
        if (command == null || command.length() > 32767 || mode < 0 || mode > 2) throw error("invalid_command_block_options");
        checkedHit(pos, null);
        requireUnwarded(pos);
        if (expectedStateId < 0 || net.minecraft.world.level.block.Block.getId(level().getBlockState(pos)) != expectedStateId)
            throw error("target_changed");
        if (!(level().getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.CommandBlockEntity entity))
            throw error("not_a_command_block");
        var oldMode = entity.getMode();
        var state = level().getBlockState(pos);
        var block = switch (mode) {
            case 0 -> net.minecraft.world.level.block.Blocks.CHAIN_COMMAND_BLOCK;
            case 1 -> net.minecraft.world.level.block.Blocks.REPEATING_COMMAND_BLOCK;
            default -> net.minecraft.world.level.block.Blocks.COMMAND_BLOCK;
        };
        var updated = block.defaultBlockState()
            .setValue(net.minecraft.world.level.block.CommandBlock.FACING, state.getValue(net.minecraft.world.level.block.CommandBlock.FACING))
            .setValue(net.minecraft.world.level.block.CommandBlock.CONDITIONAL, conditional);
        if (updated != state) {
            if (!level().setBlock(pos, updated, 2)) throw error("command_block_state_update_rejected");
            // Preserve the native command block data across its block-type change.
            entity.setBlockState(updated);
            level().getChunkAt(pos).setBlockEntity(entity);
        }
        var executor = entity.getCommandBlock();
        executor.setCommand(command);
        executor.setTrackOutput(trackOutput);
        if (!trackOutput) executor.setLastOutput(null);
        entity.setAutomatic(automatic);
        if (oldMode != entity.getMode()) entity.onModeSwitch();
        executor.onUpdated(/*? if >=1.21.11 {*/ serverLevel() /*?}*/);
        return status("updated");
    }

    /** Null title writes; a nonnull title signs with this native player's identity. */
    JsonObject editBook(int expectedMenuId, long expectedGeneration, int inventorySlot,
                        String expectedItemKey, List<String> pages, String title) {
        checkMenuAction(expectedMenuId, expectedGeneration);
        if ((inventorySlot < 0 || inventorySlot > 8) && inventorySlot != 40)
            throw error("invalid_book_slot");
        if (inventorySlot != 40 && Compat.selectedSlot(getInventory()) != inventorySlot)
            throw error("book_slot_not_selected");
        if (expectedItemKey == null || !expectedItemKey.matches("[0-9a-f]{64}"))
            throw error("invalid_book_item_key");
        if (pages == null || pages.size() > WritableBookContent.MAX_PAGES)
            throw error("invalid_book_pages");
        int pageLimit = title == null ? WritableBookContent.PAGE_EDIT_LENGTH : 8192;
        for (var page : pages) {
            if (page == null || page.length() > pageLimit) throw error("invalid_book_page_length");
        }
        if (title != null && title.length() > WrittenBookContent.TITLE_MAX_LENGTH)
            throw error("invalid_book_title_length");

        var book = getInventory().getItem(inventorySlot);
        if (!book.is(Items.WRITABLE_BOOK)) throw error("not_a_writable_book");
        if (!book.isItemEnabled(level().enabledFeatures())) throw error("item_is_disabled");
        // Singleplayer uses this exact pass-through filter. Do not bypass a custom
        // filter or start an asynchronous edit that escapes the action barrier.
        if (getTextFilter() != TextFilter.DUMMY) throw error("book_text_filter_requires_async_support");
        var items = new ScriptItems(serverLevel());
        if (!items.stack(book).get("key").getAsString().equals(expectedItemKey)) throw error("book_item_changed");

        // Prepare and validate on a copy: packet limits are looser than native
        // component/save codecs. No rejection below may leave a half-edited book.
        var updated = title == null ? book.copy() : book.transmuteCopy(Items.WRITTEN_BOOK);
        if (title == null) {
            updated.set(DataComponents.WRITABLE_BOOK_CONTENT,
                new WritableBookContent(pages.stream().map(Filterable::passThrough).toList()));
        } else {
            updated.remove(DataComponents.WRITABLE_BOOK_CONTENT);
            var content = pages.stream().map(page -> Filterable.<Component>passThrough(Component.literal(page))).toList();
            updated.set(DataComponents.WRITTEN_BOOK_CONTENT,
                new WrittenBookContent(Filterable.passThrough(title), getName().getString(), 0, content, true));
        }
        try {
            // Use the save codec directly; the convenience save() wrapper logs
            // complete component data on failure, which could include book text.
            ItemStack.CODEC.encodeStart(registryAccess().createSerializationContext(NbtOps.INSTANCE), updated)
                .getOrThrow(message -> error("invalid_book_components"));
            if (items.networkBytes(updated) > 1024 * 1024) throw error("invalid_book_components");
        } catch (RuntimeException invalid) {
            throw error("invalid_book_components");
        }
        if (title == null) book.set(DataComponents.WRITABLE_BOOK_CONTENT, updated.get(DataComponents.WRITABLE_BOOK_CONTENT));
        else getInventory().setItem(inventorySlot, updated);
        getInventory().setChanged();
        inventoryMenu.broadcastChanges();
        if (containerMenu != inventoryMenu) containerMenu.broadcastChanges();
        save();
        return menuSnapshot();
    }

    JsonObject menuSnapshot() {
        requireThread();
        ensureObservedMenu();
        containerMenu.broadcastChanges();
        var result = new JsonObject();
        result.addProperty("id", containerMenu.containerId);
        result.addProperty("generation", menuGeneration);
        if (menuTitle == null) {
            result.add("title", JsonNull.INSTANCE);
            result.add("titleNbt", JsonNull.INSTANCE);
        } else {
            result.addProperty("title", menuTitle.getString());
            var ops = registryAccess().createSerializationContext(NbtOps.INSTANCE);
            var tag = ComponentSerialization.CODEC.encodeStart(ops, menuTitle)
                .getOrThrow(message -> error("menu_title_encode_failed: " + message));
            result.add("titleNbt", ScriptNbt.typed(tag));
        }
        var properties = new JsonArray();
        for (int value : menuProperties) properties.add(value);
        result.add("properties", properties);
        // What each button of a menu whose buttons are choices makes: a stonecutter's cuts, a loom's patterns.
        var buttons = new JsonArray();
        //? if >=1.21.2 {
        var context = net.minecraft.world.item.crafting.display.SlotDisplayContext.fromLevel(level());
        if (containerMenu instanceof StonecutterMenu cutter) for (var recipe : cutter.getVisibleRecipes().entries()) {
            var made = recipe.recipe().optionDisplay().resolveForFirstStack(context);
        //?} else {
        /*if (containerMenu instanceof StonecutterMenu cutter) for (var recipe : cutter.getRecipes()) {
            var made = recipe.value().getResultItem(registryAccess());
        *///?}
            buttons.add(JsonState.object("name", ScriptGameData.name(BuiltInRegistries.ITEM.getKey(made.getItem())), "count", made.getCount()));
        } else if (containerMenu instanceof net.minecraft.world.inventory.LoomMenu loom) for (var pattern : loom.getSelectablePatterns())
            buttons.add(JsonState.object("name", pattern.unwrapKey().map(key -> ScriptGameData.name(key.identifier())).orElse("")));
        result.add("buttons", buttons);
        result.addProperty("type", menuType());
        result.addProperty("valid", validMenu());
        result.add("carried", item(containerMenu.getCarried()));
        var carried = containerMenu.getCarried();
        var slots = new JsonArray();
        for (int index = 0; index < containerMenu.slots.size(); index++) {
            var slot = containerMenu.getSlot(index);
            var entry = item(slot.getItem());
            entry.addProperty("slot", index);
            if (slot.container == getInventory()) {
                entry.addProperty("inventorySlot", slot.getContainerSlot());
                entry.addProperty("inventoryWindowSlot", inventoryMenuSlot(slot.getContainerSlot()));
                entry.addProperty("role", "inventory");
            } else if (slot instanceof net.minecraft.world.inventory.ResultSlot) {
                entry.addProperty("role", "crafting_result");
            } else if (slot.container instanceof net.minecraft.world.inventory.CraftingContainer crafting) {
                entry.addProperty("role", "crafting_input");
                entry.addProperty("craftingIndex", slot.getContainerSlot());
                entry.addProperty("craftingWidth", crafting.getWidth());
                entry.addProperty("craftingHeight", crafting.getHeight());
            } else entry.addProperty("role", "container");
            entry.addProperty("mayPickup", slot.mayPickup(this));
            entry.addProperty("mayPlaceCarried", !carried.isEmpty() && slot.mayPlace(carried));
            entry.addProperty("maxStackSize", carried.isEmpty() ? slot.getMaxStackSize() : slot.getMaxStackSize(carried));
            entry.addProperty("componentMerge", !carried.isEmpty() && !slot.getItem().isEmpty()
                && ItemStack.isSameItemSameComponents(slot.getItem(), carried));
            slots.add(entry);
        }
        result.add("slots", slots);
        return result;
    }

    JsonObject snapshot() {
        return snapshot(false);
    }

    private JsonObject snapshot(boolean terminalDeath) {
        if (terminalDeath) {
            // Observe cleanup results without synchronizing or reviving a dead body.
            requireThread();
            if (!closed || !body.isDeadOrDying() || body.level() != level())
                throw error("invalid_terminal_body_snapshot");
        } else syncBody();
        ensureObservedMenu();
        var result = new JsonObject();
        result.addProperty("mode", mode().id);
        result.addProperty("food", getFoodData().getFoodLevel());
        result.addProperty("foodSaturation", getFoodData().getSaturationLevel());
        result.addProperty("selected", Compat.selectedSlot(getInventory()));
        result.addProperty("usingItem", isUsingItem() || body.isUsingItem());
        var experience = new JsonObject();
        experience.addProperty("level", experienceLevel);
        experience.addProperty("progress", experienceProgress);
        experience.addProperty("total", totalExperience);
        experience.addProperty("seed", getEnchantmentSeed());
        result.add("experience", experience);
        var inventory = new JsonArray();
        result.addProperty("inventorySize", getInventory().getContainerSize());
        for (int slot = 0; slot < getInventory().getContainerSize(); slot++) {
            if (getInventory().getItem(slot).isEmpty()) continue;
            var entry = item(getInventory().getItem(slot));
            entry.addProperty("slot", slot);
            inventory.add(entry);
        }
        result.add("inventory", inventory);
        var equipment = new JsonObject();
        for (var slot : EquipmentSlot.values()) {
            if (slot != EquipmentSlot.BODY && !getItemBySlot(slot).isEmpty()) equipment.add(slot.getName(), item(getItemBySlot(slot)));
        }
        result.add("equipment", equipment);
        if (miningPos != null) result.add("mining", miningResult("mining"));
        var menu = new JsonObject();
        menu.addProperty("id", containerMenu.containerId);
        menu.addProperty("generation", menuGeneration);
        menu.addProperty("type", menuType());
        menu.addProperty("valid", validMenu());
        menu.addProperty("slotCount", containerMenu.slots.size());
        menu.add("carried", item(containerMenu.getCarried()));
        result.add("menu", menu);
        return result;
    }

    JsonObject scriptSnapshot(ScriptItems items, boolean terminalDeath) {
        var result = snapshot(terminalDeath);
        result.addProperty("blockInteractionRange", blockInteractionRange());
        result.add("tablist", tablist.deepCopy());
        if (editedSign != null && !editedSign.isRemoved() && editedSign.getLevel() == level()
            && level().getGameTime() <= signEditorExpires) {
            var position = editedSign.getBlockPos();
            result.add("signEditor", JsonState.object("sequence", signEditorSequence, "position",
                JsonState.object("x", position.getX(), "y", position.getY(), "z", position.getZ())));
        }
        for (var entry : result.getAsJsonArray("inventory")) {
            var item = entry.getAsJsonObject();
            item.add("stack", items.stack(getInventory().getItem(item.get("slot").getAsInt())));
        }
        var equipment = result.getAsJsonObject("equipment");
        for (var slot : EquipmentSlot.values()) {
            if (equipment.has(slot.getName()))
                equipment.getAsJsonObject(slot.getName()).add("stack", items.stack(getItemBySlot(slot)));
        }
        var menu = menuSnapshot();
        menu.getAsJsonObject("carried").add("stack", items.stack(containerMenu.getCarried()));
        for (var entry : menu.getAsJsonArray("slots")) {
            var item = entry.getAsJsonObject();
            item.add("stack", items.stack(containerMenu.getSlot(item.get("slot").getAsInt()).getItem()));
        }
        if (containerMenu instanceof MerchantMenu merchant) menu.add("merchant", merchantSnapshot(merchant, items));
        result.add("menu", menu);
        return result;
    }

    private JsonObject merchantSnapshot(MerchantMenu merchant, ScriptItems items) {
        var result = new JsonObject();
        result.addProperty("xp", merchant.getTraderXp());
        result.addProperty("futureXp", merchant.getFutureTraderXp());
        // These fields have no server-side value until sendMerchantOffers supplies them.
        if (merchantMetadataKnown) {
            result.addProperty("level", merchant.getTraderLevel());
            result.addProperty("canRestock", merchant.canRestock());
            result.addProperty("showProgressBar", merchant.showProgressBar());
        }
        result.addProperty("selectedTrade", selectedTrade);
        var offers = new JsonArray();
        for (var offer : merchant.getOffers()) {
            var entry = new JsonObject();
            entry.add("baseCostA", scriptItem(offer.getBaseCostA(), items));
            entry.add("costA", scriptItem(offer.getCostA(), items));
            entry.add("costB", scriptItem(offer.getCostB(), items));
            entry.add("result", scriptItem(offer.getResult(), items));
            entry.addProperty("uses", offer.getUses());
            entry.addProperty("maxUses", offer.getMaxUses());
            entry.addProperty("demand", offer.getDemand());
            entry.addProperty("specialPrice", offer.getSpecialPriceDiff());
            entry.addProperty("priceMultiplier", offer.getPriceMultiplier());
            entry.addProperty("xp", offer.getXp());
            entry.addProperty("outOfStock", offer.isOutOfStock());
            entry.addProperty("rewardExp", offer.shouldRewardExp());
            offers.add(entry);
        }
        result.add("offers", offers);
        return result;
    }

    private static JsonObject scriptItem(ItemStack stack, ScriptItems items) {
        var result = item(stack);
        result.add("stack", items.stack(stack));
        return result;
    }

    void save() {
        requireThread();
        syncEquipment();
        var saved = new CompoundTag();
        //? if >=1.21.5 {
        saved.put("inventory", slotted(getInventory(), net.minecraft.world.entity.player.Inventory.SLOT_OFFHAND + 1));
        saved.put("enderItems", slotted(getEnderChestInventory(), getEnderChestInventory().getContainerSize()));
        //?} else {
        /*saved.put("inventory", getInventory().save(new ListTag()));
        saved.put("enderItems", getEnderChestInventory().createTag(registryAccess()));
        *///?}
        saved.putInt("selected", Compat.selectedSlot(getInventory()));
        saved.putLong("menuGeneration", menuGeneration);
        saved.putFloat("XpP", experienceProgress);
        saved.putInt("XpLevel", experienceLevel);
        saved.putInt("XpTotal", totalExperience);
        saved.putInt("XpSeed", getEnchantmentSeed());
        //? if >=1.21.6 {
        var food = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registryAccess());
        getFoodData().addAdditionalSaveData(food);
        saved.put("food", food.buildResult());
        //?} else {
        /*var food = new CompoundTag();
        getFoodData().addAdditionalSaveData(food);
        saved.put("food", food);
        *///?}
        //? if >=1.21.9 {
        var config = getRespawnConfig();
        if (config != null) {
            var spawn = new CompoundTag();
            spawn.put("pos", Nbt.pos(config.respawnData().pos()));
            spawn.putString("dimension", config.respawnData().dimension().identifier().toString());
            spawn.putFloat("angle", config.respawnData().yaw());
            spawn.putFloat("pitch", config.respawnData().pitch());
            spawn.putBoolean("forced", config.forced());
            saved.put("respawn", spawn);
        }
        //?} else {
        /*if (getRespawnPosition() != null) {
            var respawn = net.minecraft.nbt.NbtUtils.writeBlockPos(getRespawnPosition());
            var spawn = new CompoundTag();
            spawn.put("pos", respawn);
            spawn.putString("dimension", getRespawnDimension().identifier().toString());
            spawn.putFloat("angle", getRespawnAngle());
            spawn.putBoolean("forced", isRespawnForced());
            saved.put("respawn", spawn);
        }
        *///?}
        if (!containerMenu.getCarried().isEmpty()) saved.put("cursor", Nbt.item(registryAccess(), containerMenu.getCarried()));
        var crafting = new ListTag();
        for (int slot = 1; slot <= 4; slot++) {
            var stack = inventoryMenu.getSlot(slot).getItem();
            if (stack.isEmpty()) continue;
            var entry = new CompoundTag();
            entry.putInt("slot", slot);
            entry.put("item", Nbt.item(registryAccess(), stack));
            crafting.add(entry);
        }
        saved.put("crafting", crafting);
        if (containerMenu instanceof CraftingMenu) {
            var recovery = new ListTag();
            for (int slot = 1; slot <= 9; slot++) {
                var stack = containerMenu.getSlot(slot).getItem();
                if (!stack.isEmpty()) recovery.add(Nbt.item(registryAccess(), stack));
            }
            saved.put("externalCrafting", recovery);
        }
        // Minecraft upgrades only the item data it knows about, so restore() upgrades these stacks itself.
        saved.putInt("DataVersion", net.minecraft.SharedConstants.WORLD_VERSION);
        body.getPersistentData().put("too_many_agents_hands", saved);
    }

    /** Vanilla already copied these private stacks into the destination body. Do not return or drop them twice. */
    void closeAfterTransfer() {
        requireThread();
        if (closed) return;
        containerMenu.setCarried(ItemStack.EMPTY);
        inventoryMenu.setCarried(ItemStack.EMPTY);
        for (int slot = 1; slot <= 4; slot++) inventoryMenu.getSlot(slot).set(ItemStack.EMPTY);
        if (containerMenu instanceof CraftingMenu)
            for (int slot = 1; slot <= 9; slot++) containerMenu.getSlot(slot).set(ItemStack.EMPTY);
        closeHands();
    }

    /** The body died: a player's death, by the agents' keep-inventory rule. Hunger starts over either way. */
    void bodyDied(boolean keepInventory) {
        requireThread();
        cancelMine();
        cancelUse();
        if (containerMenu != inventoryMenu) closeContainer();
        // As when a player's inventory closes, the crafting grid and cursor go back into it first.
        inventoryMenu.removed(this);
        if (!keepInventory) {
            destroyVanishingCursedItems();
            getInventory().dropAll();
            net.minecraft.world.entity.ExperienceOrb.award(serverLevel(), body.position(), Math.min(experienceLevel * 7, 100));
            experienceLevel = 0;
            experienceProgress = 0;
            totalExperience = 0;
        }
        foodData = new net.minecraft.world.food.FoodData();
        save();
    }

    void closeHands() {
        requireThread();
        if (closed) return;
        cancelMine();
        cancelUse();
        if (containerMenu != inventoryMenu) closeContainer();
        try {
            inventoryMenu.removed(this);
            save();
        } finally {
            closed = true;
            if (open.get(body) == this) open.remove(body);
        }
    }

    /** The server stopped: nothing of it is kept, however it ended. */
    static void stopped() { open.clear(); }

    private void restore() {
        var saved = Nbt.compound(body.getPersistentData(), "too_many_agents_hands");
        // Hands saved before their saves carried a version were saved by Minecraft 1.21.1.
        int version = Nbt.integer(saved, "DataVersion", 3955);
        //? if >=1.21.5 {
        unslot(getInventory(), Nbt.list(saved, "inventory"), version);
        unslot(getEnderChestInventory(), Nbt.list(saved, "enderItems"), version);
        //?} else {
        /*getInventory().load(saved.getList("inventory", 10));
        getEnderChestInventory().fromTag(saved.getList("enderItems", 10), registryAccess());
        *///?}
        Compat.select(getInventory(), Math.clamp(Nbt.integer(saved, "selected", 0), 0, 8));
        // Scripts take generations up to 2^53; anything else came from an edited or broken save.
        long generation = Nbt.longValue(saved, "menuGeneration", 0);
        menuGeneration = generation >= 0 && generation < 1L << 53 ? generation : 0;
        experienceProgress = Nbt.floatValue(saved, "XpP", 0);
        experienceLevel = Nbt.integer(saved, "XpLevel", 0);
        totalExperience = Nbt.integer(saved, "XpTotal", 0);
        enchantmentSeed = saved.get("XpSeed") instanceof net.minecraft.nbt.IntTag ? Nbt.integer(saved, "XpSeed", 0) : getRandom().nextInt();
        //? if >=1.21.6 {
        getFoodData().readAdditionalSaveData(TagValueInput.create(ProblemReporter.DISCARDING, registryAccess(), Nbt.compound(saved, "food")));
        //?} else
        //getFoodData().readAdditionalSaveData(saved.getCompound("food"));
        var spawn = Nbt.compound(saved, "respawn");
        var dimension = net.minecraft.resources.Identifier.tryParse(Nbt.string(spawn, "dimension"));
        var respawn = Nbt.pos(spawn, "pos");
        if (dimension != null && respawn.isPresent()) {
            var key = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, dimension);
            //? if >=1.21.9 {
            setRespawnPosition(new RespawnConfig(net.minecraft.world.level.storage.LevelData.RespawnData.of(key, respawn.get(),
                Nbt.floatValue(spawn, "angle", 0), Nbt.floatValue(spawn, "pitch", 0)), Nbt.flag(spawn, "forced", false)), false);
            //?} else
            //setRespawnPosition(key, respawn.get(), spawn.getFloat("angle"), spawn.getBoolean("forced"), false);
        }
        if (saved.get("cursor") instanceof CompoundTag cursor) inventoryMenu.setCarried(savedItem(cursor, version));
        Nbt.compounds(saved, "crafting").forEach(entry -> {
            int slot = Nbt.integer(entry, "slot", 0);
            if (slot >= 1 && slot <= 4) inventoryMenu.getSlot(slot).set(savedItem(Nbt.compound(entry, "item"), version));
        });
        Nbt.compounds(saved, "externalCrafting").forEach(tag -> getInventory().placeItemBackInInventory(savedItem(tag, version)
            /*? if >=26.3 {*/, net.minecraft.util.Prediction.SERVER_ONLY /*?}*/));
    }

    /** A stack these hands saved, upgraded from the game version that saved it. */
    private ItemStack savedItem(net.minecraft.nbt.Tag tag, int version) {
        if (version < net.minecraft.SharedConstants.WORLD_VERSION) tag = net.minecraft.util.datafix.DataFixers.getDataFixer().update(
            net.minecraft.util.datafix.fixes.References.ITEM_STACK, new com.mojang.serialization.Dynamic<>(NbtOps.INSTANCE, tag),
            version, net.minecraft.SharedConstants.WORLD_VERSION).getValue();
        return Nbt.item(registryAccess(), tag);
    }

    //? if >=1.21.5 {
    /**
     * A container's first slots as a list of stacks, each with its Slot. The inventory's armor is saved in slots 100 to
     * 103 and its offhand in 150, where these saves have always had them.
     */
    private ListTag slotted(Container container, int size) {
        var list = new ListTag();
        for (int slot = 0; slot < size; slot++) {
            var stack = container.getItem(slot);
            if (stack.isEmpty()) continue;
            var entry = (CompoundTag) Nbt.item(registryAccess(), stack);
            boolean equipment = container == getInventory() && slot >= net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE;
            entry.putByte("Slot", (byte) (!equipment ? slot : slot == net.minecraft.world.entity.player.Inventory.SLOT_OFFHAND ? 150 : slot + 64));
            list.add(entry);
        }
        return list;
    }

    /** Puts back the stacks slotted() saved. */
    private void unslot(Container container, ListTag list, int version) {
        for (var tag : list) {
            if (!(tag instanceof CompoundTag entry)) continue;
            int slot = entry.getByteOr("Slot", (byte) 0) & 255;
            if (container == getInventory() && slot >= net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE)
                slot = slot >= 100 && slot < 104 ? slot - 64 : slot == 150 ? net.minecraft.world.entity.player.Inventory.SLOT_OFFHAND : -1;
            if (slot >= 0 && slot < container.getContainerSize()) container.setItem(slot, savedItem(entry, version));
        }
    }
    //?}

    /** Shows the stack in the body's hand without touching the inventory; null shows the selected item again. */
    void show(ItemStack stack) {
        shown = stack;
    }

    /** Whether the hands dress this slot of the body. An animal's own armour and a saddle are the body's. */
    static boolean dresses(EquipmentSlot slot) {
        return slot.getType() == EquipmentSlot.Type.HAND || slot.getType() == EquipmentSlot.Type.HUMANOID_ARMOR;
    }

    private void syncEquipment() {
        for (var slot : EquipmentSlot.values()) {
            if (!dresses(slot)) continue;
            var current = getItemBySlot(slot);
            var old = previousEquipment.getOrDefault(slot, ItemStack.EMPTY);
            if (!ItemStack.matches(old, current)) {
                // FakePlayer skips LivingEntity.tick's equipment attribute updates; perform that native sequence here.
                old.forEachModifier(slot, (attribute, modifier) -> {
                    var instance = getAttributes().getInstance(attribute);
                    if (instance != null) instance.removeModifier(modifier);
                });
                EnchantmentHelper.stopLocationBasedEffects(old, this, slot);
                current.forEachModifier(slot, (attribute, modifier) -> {
                    var instance = getAttributes().getInstance(attribute);
                    if (instance != null) {
                        instance.removeModifier(modifier.id());
                        instance.addTransientModifier(modifier);
                    }
                });
                EnchantmentHelper.runLocationChangedEffects(serverLevel(), current, this, slot);
                NeoForge.EVENT_BUS.post(new LivingEquipmentChangeEvent(this, slot, old, current));
                previousEquipment.put(slot, current.copy());
            }
            var visible = slot == EquipmentSlot.MAINHAND && shown != null ? shown : current;
            if (!ItemStack.matches(body.getItemBySlot(slot), visible)) body.setItemSlot(slot, visible.copy());
            body.setDropChance(slot, 0);
        }
    }

    private boolean validMenu() {
        if (!containerMenu.stillValid(this)) return false;
        if (containerMenu == inventoryMenu) return true;
        if (menuOrigin != null) return serverLevel().hasChunkAt(menuOrigin) && isWithinBlockInteractionRange(menuOrigin, 0)
            && serverLevel().mayInteract(this, menuOrigin);
        return menuEntity == null || canReach(menuEntity);
    }

    private BlockHitResult checkedHit(BlockPos pos, Direction face) {
        checkBlockAccess(pos);
        var eye = getEyePosition();
        if (!isWithinBlockInteractionRange(pos, 0)) throw error(String.format(java.util.Locale.ROOT,
            "block_out_of_reach: %.2f blocks from your eyes, reach is %.2f; approach it first", Math.sqrt(new AABB(pos).distanceToSqr(eye)), blockInteractionRange()));
        var sight = sight(eye, pos, face);
        if (sight.hit() != null) return sight.hit();
        var blockerPos = sight.blocker();
        if (blockerPos == null) throw error(face == null ? "block_face_obstructed: no face is visible from your eyes"
            : "block_face_obstructed: the " + face.getName() + " face is not visible from your eyes");
        throw error("block_face_obstructed: " + BuiltInRegistries.BLOCK.getKey(level().getBlockState(blockerPos).getBlock()).getPath()
            + " at " + blockerPos.getX() + "," + blockerPos.getY() + "," + blockerPos.getZ() + " is in the way");
    }

    // Walking up to a block stops this far inside reach, so a body that drifts a little (hovering, settling) keeps it.
    static final double APPROACH_SLACK = 0.25;

    // Whether the body could dig or use the block now: allowed, within reach (less slack) and with a face in view.
    // Given a face, whether it could place against that face.
    boolean canWork(BlockPos pos, Direction face) { return canWork(pos, face, 0); }

    boolean canWork(BlockPos pos, Direction face, double slack) {
        syncBody();
        try { checkBlockAccess(pos); } catch (IllegalStateException denied) { return false; }
        return isWithinBlockInteractionRange(pos, -slack) && inView(getEyePosition(), pos, face, blockInteractionRange() - slack);
    }

    // Whether eyes at this point would have the block within reach, with the approach's slack, and in view.
    boolean canWorkFrom(Vec3 eye, BlockPos pos, Direction face) {
        double range = blockInteractionRange() - APPROACH_SLACK;
        return new AABB(pos).distanceToSqr(eye) < range * range && inView(eye, pos, face, range);
    }

    boolean inView(Vec3 eye, BlockPos pos, Direction face, double reach) {
        if (!fluidCell(pos)) return sight(eye, pos, face).hit() != null || face != null && intoFace(eye, pos, face) != null;
        // Water or lava is met at its surface by a ray that ends at reach (a bucket's, a boat's), so it takes a point
        // of the surface in view and in reach: seeing the cell beside it, or a far part of it, isn't enough.
        if (face != null) return aimFrom(eye, pos, face, reach) != null;
        for (var side : Direction.values()) if (aimFrom(eye, pos, side, reach) != null) return true;
        return false;
    }

    private boolean fluidCell(BlockPos pos) {
        return level().getBlockState(pos).getShape(level(), pos).isEmpty() && !level().getFluidState(pos).isEmpty();
    }

    // A visible point on the block (on the given face, if any), or else the first block in the way.
    private record Sight(BlockHitResult hit, BlockPos blocker) {}

    private static final double[][] FACE_POINTS = {{.5, .5}, {.1, .1}, {.9, .1}, {.1, .9}, {.9, .9}};

    private Sight sight(Vec3 eye, BlockPos pos, Direction face) {
        BlockPos blockerPos = null;
        var candidates = face == null ? Direction.values() : new Direction[]{face};
        var shape = level().getBlockState(pos).getShape(level(), pos, net.minecraft.world.phys.shapes.CollisionContext.of(body));
        if (fluidCell(pos)) shape = level().getFluidState(pos).getShape(level(), pos);
        // An empty cell (where an entity stands, say) is in view when its cube is.
        if (shape.isEmpty() && face == null) shape = net.minecraft.world.phys.shapes.Shapes.block();
        // Eyes inside the block (standing in a crop) see every face; otherwise a face whose plane they are behind can't be seen.
        boolean inside = shape.bounds().move(pos).contains(eye);
        // Aim just inside the real outline: chests, slabs and stairs do not fill their block cube.
        // Try each face's middle, then towards its corners, as a player clicks whatever part of a door the wall beside it doesn't hide.
        for (var box : shape.toAabbs()) {
            for (var candidate : candidates) {
                if (!inside && !facing(eye, box.move(pos), candidate)) continue;
                for (var at : FACE_POINTS) {
                    double x = net.minecraft.util.Mth.lerp(at[0], box.minX, box.maxX), y = net.minecraft.util.Mth.lerp(at[1], box.minY, box.maxY),
                        z = net.minecraft.util.Mth.lerp(candidate.getAxis() == Direction.Axis.Y ? at[1] : at[0], box.minZ, box.maxZ);
                    var local = switch (candidate) {
                        case WEST -> new Vec3(box.minX + 0.0001, y, z);
                        case EAST -> new Vec3(box.maxX - 0.0001, y, z);
                        case DOWN -> new Vec3(x, box.minY + 0.0001, z);
                        case UP -> new Vec3(x, box.maxY - 0.0001, z);
                        case NORTH -> new Vec3(x, y, box.minZ + 0.0001);
                        case SOUTH -> new Vec3(x, y, box.maxZ - 0.0001);
                    };
                    var point = Vec3.atLowerCornerOf(pos).add(local);
                    if (!loadedLine(eye, point)) continue;
                    // Like the vanilla server, plants and other blocks without collision don't hide what's behind them.
                    var blocker = level().clip(new ClipContext(eye, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, body));
                    if (blocker.getType() == HitResult.Type.BLOCK && !blocker.getBlockPos().equals(pos)) {
                        if (blockerPos == null) blockerPos = blocker.getBlockPos();
                        continue;
                    }
                    var hit = shape.clip(eye, point, pos);
                    // The face is the one aimed at, so naming it later finds the same point in view.
                    if (hit != null && (hit.isInside() || hit.getDirection() == candidate)) return new Sight(hit, null);
                }
            }
        }
        return new Sight(null, blockerPos);
    }

    // Whether the eyes are on the outer side of this face of the box.
    private static boolean facing(Vec3 eye, AABB box, Direction face) {
        return switch (face) {
            case WEST -> eye.x < box.minX;
            case EAST -> eye.x > box.maxX;
            case DOWN -> eye.y < box.minY;
            case UP -> eye.y > box.maxY;
            case NORTH -> eye.z < box.minZ;
            case SOUTH -> eye.z > box.maxZ;
        };
    }

    private void checkBlockAccess(BlockPos pos) {
        if (pos.getY() < level().getMinY() || pos.getY() >= level().getMinY() + level().getHeight()) throw error("outside_build_height");
        if (!serverLevel().hasChunkAt(pos)) throw error("target_chunk_unloaded");
        if (!level().getWorldBorder().isWithinBounds(pos)) throw error("target_outside_world_border");
        if (!serverLevel().mayInteract(this, pos)) throw error("world_interaction_denied");
    }

    /** Active wards keep agents from changing their blocks; see Wards. */
    void requireUnwarded(BlockPos pos) {
        if (toomanyagents.wards.Wards.locked(serverLevel(), pos)) throw error("block_is_warded");
    }

    private boolean clearLine(Vec3 point) { return clearLine(point, null); }

    /** Nothing solid between the eyes and this point, but for the block it's in, if named. */
    private boolean clearLine(Vec3 point, BlockPos within) {
        var from = getEyePosition();
        if (!loadedLine(from, point)) return false;
        var hit = level().clip(new ClipContext(from, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, body));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(within);
    }

    private boolean loadedLine(Vec3 from, Vec3 to) {
        var box = new AABB(from, to);
        return serverLevel().hasChunksAt(BlockPos.containing(box.minX, box.minY, box.minZ), BlockPos.containing(box.maxX, box.maxY, box.maxZ));
    }

    private void requireIdleHands() {
        if (miningPos != null) throw error("hands_busy_mining");
        requireNotUsingItem();
    }

    private void requireNotUsingItem() {
        if (isUsingItem() || body.isUsingItem()) throw error("hands_busy_using_item: you're still using your "
            + name(body.isUsingItem() ? body.getUseItem() : getUseItem()) + "; release or stop it first with bot.deactivateItem()");
    }

    private void requireThread() {
        if (!serverLevel().getServer().isSameThread()) throw error("hands_require_server_thread");
    }

    private JsonObject miningResult(String state) {
        var result = status(state);
        result.addProperty("progress", Math.min(1, miningProgress));
        result.addProperty("face", miningFace.get3DDataValue());
        result.add("position", Observations.position(Vec3.atLowerCornerOf(miningPos)));
        result.addProperty("block", BuiltInRegistries.BLOCK.getKey(miningState.getBlock()).toString());
        return result;
    }

    private static int inventoryMenuSlot(int inventory) {
        if (inventory < 9) return inventory + 36;
        if (inventory < 36) return inventory;
        if (inventory == 40) return 45;
        return 44 - inventory;
    }

    private static JsonObject item(ItemStack stack) {
        var result = new JsonObject();
        result.addProperty("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        result.addProperty("count", stack.getCount());
        result.addProperty("maxStackSize", stack.getMaxStackSize());
        if (!stack.isEmpty()) {
            result.addProperty("name", stack.getHoverName().getString());
            result.addProperty("damage", stack.getDamageValue());
            result.addProperty("maxDamage", stack.getMaxDamage());
        }
        return result;
    }

    /** Why vanilla refused to place a block here, checked in the order BlockItem does. */
    private String placementFailure(BlockPlaceContext placement) {
        var pos = placement.getClickedPos();
        String at = " at " + pos.getX() + "," + pos.getY() + "," + pos.getZ();
        if (!placement.canPlace()) return "the spot is taken by " + name(level().getBlockState(pos)) + at;
        var block = ((net.minecraft.world.item.BlockItem) placement.getItemInHand().getItem()).getBlock();
        var state = block.getStateForPlacement(placement);
        if (state == null) return name(block.defaultBlockState()) + " can't be placed" + at + " from this side";
        if (!state.canSurvive(level(), pos)) return name(state) + " can't survive" + at + "; it needs a different supporting block";
        var shape = state.getCollisionShape(level(), pos, net.minecraft.world.phys.shapes.CollisionContext.of(this));
        if (!shape.isEmpty()) for (var entity : level().getEntities((Entity) null, shape.bounds().move(pos)))
            if (!entity.isRemoved() && entity.blocksBuilding)
                return (entity == body ? "you are" : entity.getName().getString() + " is") + " standing" + at;
        return "Minecraft refused the placement" + at;
    }

    private static String name(ItemStack stack) { return BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath(); }

    private static String name(net.minecraft.world.level.block.state.BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
    }

    private static JsonObject interaction(InteractionResult outcome) {
        var result = status(outcome.consumesAction() ? "consumed" : outcome == InteractionResult.FAIL ? "failed" : "passed");
        //? if >=1.21.2 {
        result.addProperty("interaction", outcome instanceof InteractionResult.Success success ? success.shouldSwing() ? "success" : "consume"
            : outcome instanceof InteractionResult.Fail ? "fail" : "pass");
        //?} else
        //result.addProperty("interaction", outcome.name().toLowerCase(java.util.Locale.ROOT));
        return result;
    }

    private static JsonObject status(String state) {
        var result = new JsonObject();
        result.addProperty("status", state);
        return result;
    }

    private static IllegalStateException error(String message) { return new IllegalStateException(message); }
}
