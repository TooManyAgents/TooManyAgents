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
    /** BB's provider ids, as its ACP plugin checks custom agent ids. */
    private static final java.util.regex.Pattern PROVIDER_ID = java.util.regex.Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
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

        /** Dipped in a project its holder's BB has. Otherwise the rod looks and casts like a plain one, but keeps its reference. */
        public boolean hasProject() { return !projectId.isEmpty(); }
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

    /** The rod's head: 0 bare for BB's default provider, then one per ProviderMarks name, then the generic head. */
    public static int head(ItemStack stack) {
        String provider = settings(stack).providerId();
        return provider.isEmpty() ? 0 : 1 + toomanyagents.ProviderMarks.order(provider);
    }

    /** Server: picks a provider for the rod in an inventory slot. */
    public static void pickProvider(ItemStack stack, String providerId) {
        // Any well-formed id: a guest's providers are in its own BB, which the host can't see.
        if (stack.getItem() instanceof SummoningRod && (providerId.isEmpty() || PROVIDER_ID.matcher(providerId).matches()))
            stack.set(Stations.ROD_DATA.get(), settings(stack).withProvider(providerId));
    }

    /** Server: casts the rod in the player's hand, unless it isn't one or is cooling down. The orb carries the spawn request to where it lands. */
    public static void cast(ServerPlayer caster, InteractionHand hand, String spawn) {
        var stack = caster.getItemInHand(hand);
        if (!(stack.getItem() instanceof SummoningRod) || caster.getCooldowns().isOnCooldown(stack.getItem())) return;
        var rod = settings(stack);
        // A rod without a project casts into this world, in the world project's white.
        caster.level().addFreshEntity(new SummoningOrb(caster, ProjectColor.worldRgb(rod.hasProject() ? rod.color() : "white"), spawn));
        caster.getCooldowns().addCooldown(stack.getItem(), COOLDOWN);
        caster.level().playSound(null, caster.getX(), caster.getEyeY(), caster.getZ(), SoundEvents.TRIDENT_THROW.value(), SoundSource.PLAYERS, 0.5F, 1.5F);
        caster.level().playSound(null, caster.getX(), caster.getEyeY(), caster.getZ(), SoundEvents.ILLUSIONER_CAST_SPELL, SoundSource.PLAYERS, 0.45F, 1.6F);
    }

    /**
     * Dipping into a project block takes its project, or clears the rod's when the block has none. Another player's
     * block only says whose it is: its project is in their BB.
     */
    @Override public InteractionResult useOn(UseOnContext context) {
        var level = context.getLevel();
        if (!(level.getBlockEntity(context.getClickedPos()) instanceof ProjectBlockEntity block)) return InteractionResult.PASS;
        // Only the host knows whose the block is, so the client just waits for it: no swing or sound of its own.
        if (!(level instanceof ServerLevel server)) return InteractionResult.CONSUME;
        var holder = Stations.actor(context.getPlayer());
        if (!Stations.owns(holder, block.owner())) {
            if (context.getPlayer() instanceof ServerPlayer player && !Stations.machine(player) && !(player instanceof toomanyagents.AgentHands))
                player.displayClientMessage(net.minecraft.network.chat.Component.literal(Stations.refusal(server.getServer(), holder, block.owner(), "project block", "")), true);
            return InteractionResult.FAIL;
        }
        var stack = context.getItemInHand();
        var settings = settings(stack);
        var index = StationIndex.get(server.getServer());
        String projectId = index.project(holder, block.projectRef());
        String indexed = index.color(holder, projectId);
        stack.set(Stations.ROD_DATA.get(), new Settings(settings.providerId(), block.projectRef(), projectId, ProjectColor.valid(indexed) ? indexed : block.color()));
        level.playSound(null, context.getClickedPos(), SoundEvents.DYE_USE, SoundSource.PLAYERS, 1.0F, block.projectRef().isEmpty() ? 0.7F : 1.0F);
        return InteractionResult.SUCCESS;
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
        if (settings.projectRef().isEmpty()) return;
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
            default -> layer - 4 == head(stack);
        };
    }

    /** Dyes the wool in the project's color. */
    public static int tint(ItemStack stack, int layer) {
        return layer == 3 ? 0xFF000000 | ProjectColor.worldRgb(settings(stack).color()) : -1;
    }
}
