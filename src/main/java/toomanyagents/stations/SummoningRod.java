package toomanyagents.stations;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import toomanyagents.ProjectColor;

/** Summons agents with a provider, picked in the inventory like a bundle's item, into a project dipped from a project block. */
public final class SummoningRod extends Item {
    /** Provider ids in the order of the model's head layers. Blank is BB's default provider. */
    public static final List<String> PROVIDERS = List.of("", "claude-code", "codex", "acp-cursor", "acp-grok", "acp-hermes-agent", "pi", "acp-opencode", "acp-omp");
    private static final int COOLDOWN = 20;

    /** Also the tooltip's picker. Like stations, saves carry the portable project reference and never the resolved projectId. */
    public record Settings(String providerId, String projectRef, String projectId, String color) implements TooltipComponent {
        static final Settings BLANK = new Settings("", "", "", "");
        static final Codec<Settings> CODEC = toomanyagents.TooManyAgents.tolerant(RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("providerId", "").forGetter(Settings::providerId),
            Codec.STRING.optionalFieldOf("projectRef", "").forGetter(Settings::projectRef),
            Codec.STRING.optionalFieldOf("color", "").forGetter(Settings::color)
        ).apply(instance, (providerId, projectRef, color) -> new Settings(providerId, projectRef, "", color))));
        static final StreamCodec<ByteBuf, Settings> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, Settings::providerId, ByteBufCodecs.STRING_UTF8, Settings::projectRef,
            ByteBufCodecs.STRING_UTF8, Settings::projectId, ByteBufCodecs.STRING_UTF8, Settings::color, Settings::new);

        public boolean hasProject() { return !projectRef.isEmpty(); }
        public Settings withProvider(String providerId) { return new Settings(providerId, projectRef, projectId, color); }
    }

    SummoningRod(Properties properties) {
        // Reaches agents a little past arm's length, to hit them or open their chat.
        super(properties.attributes(ItemAttributeModifiers.builder().add(Attributes.ENTITY_INTERACTION_RANGE,
            new AttributeModifier(ResourceLocation.fromNamespaceAndPath("too_many_agents", "summoning_rod_reach"), 2, AttributeModifier.Operation.ADD_VALUE),
            EquipmentSlotGroup.MAINHAND).build().withTooltip(false)));
    }

    public static Settings settings(ItemStack stack) {
        var settings = stack.get(Stations.ROD_DATA.get());
        return settings == null ? Settings.BLANK : settings;
    }

    /** The rod's place in PROVIDERS. An unknown provider shows as none. */
    public static int provider(ItemStack stack) { return Math.max(0, PROVIDERS.indexOf(settings(stack).providerId())); }

    /** Server: picks a provider for the rod in an inventory slot. */
    public static void pickProvider(ItemStack stack, String providerId) {
        if (stack.getItem() instanceof SummoningRod && PROVIDERS.contains(providerId))
            stack.set(Stations.ROD_DATA.get(), settings(stack).withProvider(providerId));
    }

    // A guest's casts in flight, by nonce, newest last: their spawn requests never leave this client. Any thread.
    private static final java.util.LinkedHashMap<String, String> CASTS = new java.util.LinkedHashMap<>();

    /**
     * A guest's client: asks the host to cast the rod in hand. Only a nonce goes with the cast, and only a landing that
     * names it summons, so the host can't make this client summon what it didn't cast.
     */
    public static void castFromGuest(InteractionHand hand, String spawn) {
        String nonce = java.util.UUID.randomUUID().toString();
        synchronized (CASTS) {
            CASTS.put(nonce, spawn);
            while (CASTS.size() > 16) CASTS.remove(CASTS.keySet().iterator().next());
        }
        var message = new com.google.gson.JsonObject();
        message.addProperty("hand", hand.name());
        message.addProperty("nonce", nonce);
        toomanyagents.Link.publish("castRod", message);
    }

    /** A guest's client: the spawn request of its own cast that landed, once, or null for any other. */
    public static String landed(String nonce) {
        synchronized (CASTS) { return CASTS.remove(nonce); }
    }

    /** Server: casts the rod in the player's hand, unless it isn't one or is cooling down. The orb carries the spawn request to where it lands. */
    public static void cast(ServerPlayer caster, InteractionHand hand, String spawn) {
        var stack = caster.getItemInHand(hand);
        if (!(stack.getItem() instanceof SummoningRod) || caster.getCooldowns().isOnCooldown(stack.getItem())) return;
        var rod = settings(stack);
        // A rod without a project casts into this world, in the world project's light gray.
        caster.level().addFreshEntity(new SummoningOrb(caster, ProjectColor.worldRgb(rod.hasProject() ? rod.color() : "light_gray"), spawn));
        caster.getCooldowns().addCooldown(stack.getItem(), COOLDOWN);
        caster.level().playSound(null, caster.getX(), caster.getEyeY(), caster.getZ(), SoundEvents.TRIDENT_THROW.value(), SoundSource.PLAYERS, 0.5F, 1.5F);
        caster.level().playSound(null, caster.getX(), caster.getEyeY(), caster.getZ(), SoundEvents.ILLUSIONER_CAST_SPELL, SoundSource.PLAYERS, 0.45F, 1.6F);
    }

    /** The client's: whether its player placed what was recorded as placed by this player (null is the world's owner). */
    public static volatile java.util.function.Predicate<java.util.UUID> clientPlaced = placer -> true;

    /**
     * Dipping into a project block takes its project, or clears the rod's when the block has none. Another player's
     * block does nothing: its project is in their BB.
     */
    @Override public InteractionResult useOn(UseOnContext context) {
        var level = context.getLevel();
        if (!(level.getBlockEntity(context.getClickedPos()) instanceof ProjectBlockEntity block)) return InteractionResult.PASS;
        var holder = Stations.actor(context.getPlayer());
        boolean own = level instanceof ServerLevel server ? Stations.owns(server.getServer(), holder, block.owner()) : clientPlaced.test(block.owner());
        if (!own) return InteractionResult.FAIL;
        var stack = context.getItemInHand();
        var settings = settings(stack);
        if (level instanceof ServerLevel server) {
            var index = StationIndex.get(server.getServer());
            String projectId = index.project(holder, block.projectRef());
            String indexed = index.color(holder, projectId);
            stack.set(Stations.ROD_DATA.get(), new Settings(settings.providerId(), block.projectRef(), projectId, ProjectColor.valid(indexed) ? indexed : block.color()));
        }
        level.playSound(context.getPlayer(), context.getClickedPos(), SoundEvents.DYE_USE, SoundSource.PLAYERS, 1.0F, block.projectRef().isEmpty() ? 0.7F : 1.0F);
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    /** Raised to cast; see the client's RodCasting. Dipping into a project block comes first. */
    @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        player.startUsingItem(hand);
        return InteractionResultHolder.consume(player.getItemInHand(hand));
    }

    @Override public int getUseDuration(ItemStack stack, LivingEntity entity) { return 72000; }

    @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.NONE; }

    /** Resolve the portable project reference after loading, and follow the project's color. */
    @Override public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        super.inventoryTick(stack, level, entity, slot, selected);
        if (!(level instanceof ServerLevel server) || entity.tickCount % 20 != 0) return;
        var settings = settings(stack);
        if (!settings.hasProject()) return;
        // Its project is the one the reference names in its holder's BB.
        var index = StationIndex.get(server.getServer());
        var holder = Stations.actor(entity);
        String projectId = index.project(holder, settings.projectRef());
        String indexed = index.color(holder, projectId);
        String color = ProjectColor.valid(indexed) ? indexed : settings.color();
        if (!projectId.equals(settings.projectId()) || !color.equals(settings.color()))
            stack.set(Stations.ROD_DATA.get(), new Settings(settings.providerId(), settings.projectRef(), projectId, color));
    }

    @Override public Optional<TooltipComponent> getTooltipImage(ItemStack stack) { return Optional.of(settings(stack)); }

    /**
     * Which of the model's layers the rod shows: 0 rod, 1 bare wood, 2 the knot's wood, 3 the wool, then one head per provider.
     * One model covers every provider and project; only the bare rod's icon is cropped differently.
     */
    public static boolean shows(ItemStack stack, int layer) {
        boolean project = settings(stack).hasProject();
        return switch (layer) {
            case 0 -> true;
            case 1 -> !project;
            case 2, 3 -> project;
            default -> layer - 4 == provider(stack);
        };
    }

    /** Dyes the wool in the project's color. */
    public static int tint(ItemStack stack, int layer) {
        return layer == 3 ? 0xFF000000 | ProjectColor.worldRgb(settings(stack).color()) : -1;
    }
}
