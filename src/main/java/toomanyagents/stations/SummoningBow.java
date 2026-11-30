package toomanyagents.stations;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.Optional;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
//? if <26.3
/*import net.minecraft.world.InteractionResultHolder;*/
import net.minecraft.world.entity.Entity;
//? if >=26.3
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.component.ItemAttributeModifiers;
//? if >=26.3 {
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.component.TooltipDisplay;
import org.jspecify.annotations.Nullable;
//?}
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import toomanyagents.ProjectColor;

/**
 * Summons agents with a provider, picked in the inventory like a bundle's item, into a project dipped from a project block.
 * Drawn like a bow; see the client's BowCasting for what holding it charges. The soul bow and the wooden spawn bow differ
 * only in their wood and fire.
 */
public final class SummoningBow extends Item {
    /** BB's provider ids, as its ACP plugin checks custom agent ids. */
    private static final java.util.regex.Pattern PROVIDER_ID = java.util.regex.Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final int COOLDOWN = 20;
    /** Ticks to draw it fully, quicker than a vanilla bow, after which it charges through the presets. */
    public static final int DRAW = 12;
    /** Ticks before a release shoots at all, as with a vanilla bow. Until fully drawn it shoots the first preset. */
    public static final int LOOSE = 3;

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

        /** Dipped in a project its holder's BB has. Otherwise the bow looks and casts like a plain one, but keeps its reference. */
        public boolean hasProject() { return !projectId.isEmpty(); }
        public Settings withProvider(String providerId) { return new Settings(providerId, projectRef, projectId, color); }
    }

    /** Burns with soul fire rather than plain fire. */
    public final boolean soul;

    SummoningBow(Properties properties, boolean soul) {
        // Reaches agents a little past arm's length, to hit them or open their chat.
        super(properties.attributes(ItemAttributeModifiers.builder().add(Attributes.ENTITY_INTERACTION_RANGE,
            new AttributeModifier(Identifier.fromNamespaceAndPath("too_many_agents", "summoning_bow_reach"), 2, AttributeModifier.Operation.ADD_VALUE),
            //? if >=26.3 {
            EquipmentSlotGroup.MAINHAND).build()).component(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT.withHidden(DataComponents.ATTRIBUTE_MODIFIERS, true)));
            //?} else
            /*EquipmentSlotGroup.MAINHAND).build().withTooltip(false)));*/
        this.soul = soul;
    }

    public static Settings settings(ItemStack stack) {
        var settings = stack.get(Stations.BOW_DATA.get());
        return settings == null ? Settings.BLANK : settings;
    }

    /** The bow's mark: none before it has a provider, then one per ProviderMarks name, then the generic mark. */
    public static int mark(ItemStack stack) {
        String provider = settings(stack).providerId();
        return provider.isEmpty() ? -1 : toomanyagents.ProviderMarks.order(provider);
    }

    /** How hard a release after ticks of drawing shoots, from 0 to 1: a vanilla bow's curve, over this bow's quicker draw. */
    public static float power(int ticks) {
        float drawn = ticks / (float) DRAW;
        return Math.min(1, (drawn * drawn + drawn * 2) / 3);
    }

    /** Server: picks a provider for the bow in an inventory slot. */
    public static void pickProvider(ItemStack stack, String providerId) {
        // Any well-formed id: a guest's providers are in its own BB, which the host can't see.
        if (stack.getItem() instanceof SummoningBow && PROVIDER_ID.matcher(providerId).matches())
            stack.set(Stations.BOW_DATA.get(), settings(stack).withProvider(providerId));
    }

    /**
     * Server: casts the bow in the player's hand after drawing it for ticks, unless it isn't one or is cooling down. The
     * orb carries the spawn request to where it lands.
     */
    public static void cast(ServerPlayer caster, InteractionHand hand, String spawn, int ticks) {
        var stack = caster.getItemInHand(hand);
        if (!(stack.getItem() instanceof SummoningBow item) || caster.getCooldowns().isOnCooldown(/*? if >=1.21.2 {*/stack/*?} else {*//*item*//*?}*/)) return;
        var bow = settings(stack);
        float power = power(ticks);
        // A bow without a project casts into this world, in the world project's white.
        caster.level().addFreshEntity(new SummoningOrb(caster, ProjectColor.worldRgb(bow.hasProject() ? bow.color() : "white"), spawn, power, item.soul));
        // One cooldown for both bows, so swapping to the other doesn't cast again sooner.
        //? if >=1.21.2 {
        Stations.BOWS.forEach(each -> caster.getCooldowns().addCooldown(new ItemStack(each.get()), COOLDOWN));
        //?} else
        /*Stations.BOWS.forEach(each -> caster.getCooldowns().addCooldown(each.get(), COOLDOWN));*/
        caster.level().playSound(null, caster.getX(), caster.getY(), caster.getZ(), SoundEvents.TRIAL_SPAWNER_OMINOUS_ACTIVATE, SoundSource.PLAYERS, 1.0F, 1.0F);
    }

    /**
     * Dipping into a project block takes its project, or clears the bow's when the block has none. Another player's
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
                toomanyagents.Compat.tell(player, net.minecraft.network.chat.Component.literal(Stations.refusal(server.getServer(), holder, block.owner(), "project block", "")), true);
            return InteractionResult.FAIL;
        }
        var stack = context.getItemInHand();
        var settings = settings(stack);
        var index = StationIndex.get(server.getServer());
        String projectId = index.project(holder, block.projectRef());
        String indexed = index.color(holder, projectId);
        stack.set(Stations.BOW_DATA.get(), new Settings(settings.providerId(), block.projectRef(), projectId, ProjectColor.valid(indexed) ? indexed : block.color()));
        level.playSound(null, context.getClickedPos(), SoundEvents.DYE_USE, SoundSource.PLAYERS, 1.0F, block.projectRef().isEmpty() ? 0.7F : 1.0F);
        return InteractionResult.SUCCESS;
    }

    /** Drawn to shoot; see the client's BowCasting. Dipping into a project block comes first. */
    //? if >=26.3 {
    @Override public InteractionResult use(Level level, Player player, InteractionHand hand) {
        player.startUsingItem(hand);
        return InteractionResult.CONSUME;
    }
    //?} else {
    /*@Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        player.startUsingItem(hand);
        return InteractionResultHolder.consume(player.getItemInHand(hand));
    }
    *///?}

    @Override public int getUseDuration(ItemStack stack, LivingEntity entity) { return 72000; }

    @Override public ItemUseAnimation getUseAnimation(ItemStack stack) { return ItemUseAnimation.BOW; }

    /** Resolve the portable project reference after loading, and follow the project's color. */
    //? if >=26.3 {
    @Override public void inventoryTick(ItemStack stack, ServerLevel server, Entity entity, @Nullable EquipmentSlot slot) {
        super.inventoryTick(stack, server, entity, slot);
        if (entity.tickCount % 20 != 0) return;
    //?} else {
    /*@Override public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        super.inventoryTick(stack, level, entity, slot, selected);
        if (!(level instanceof ServerLevel server) || entity.tickCount % 20 != 0) return;
    *///?}
        var settings = settings(stack);
        if (settings.projectRef().isEmpty()) return;
        // Its project is the one the reference names in its holder's BB.
        var index = StationIndex.get(server.getServer());
        var holder = Stations.actor(entity);
        String projectId = index.project(holder, settings.projectRef());
        String indexed = index.color(holder, projectId);
        String color = ProjectColor.valid(indexed) ? indexed : settings.color();
        if (!projectId.equals(settings.projectId()) || !color.equals(settings.color()))
            stack.set(Stations.BOW_DATA.get(), new Settings(settings.providerId(), settings.projectRef(), projectId, color));
    }

    @Override public Optional<TooltipComponent> getTooltipImage(ItemStack stack) { return Optional.of(settings(stack)); }

    /**
     * The model's layers: 0 the bow and string, then the arrowhead's light, dye and dark tones, a mark and its chain per
     * provider, the shaft's light top and dark bottom, then the charge lit along the shaft's bottom.
     */
    private static final int HEAD = 1, MARKS = 4, SHAFT = MARKS + toomanyagents.ProviderMarks.NAMES.size() + 1, CHARGE = SHAFT + 2;

    /** Which of the model's layers a bow with this mark (see mark) shows: its own provider's mark, and everything else. */
    public static boolean shows(int mark, int layer) {
        return layer < MARKS || layer >= SHAFT || layer - MARKS == mark;
    }

    /** Whether a layer is a mark and its chain, which swing while the bow is held. */
    public static boolean swings(int layer) { return layer >= MARKS && layer < SHAFT; }

    /**
     * The whole arrow is the project's dye: the head in a highlight, the dye and a shadow, the shaft greyed and dim until
     * the charge lights its bottom row in the head's dye.
     */
    public static int tint(ItemStack stack, int layer) {
        if (layer < HEAD || layer >= MARKS && layer < SHAFT) return -1;
        var settings = settings(stack);
        int dye = ProjectColor.worldRgb(settings.hasProject() ? settings.color() : "white");
        if (layer < MARKS) return 0xFF000000 | litArrow(dye)[layer - HEAD];
        if (layer >= CHARGE) return 0xFF000000 | dye;
        return 0xFF000000 | (layer == SHAFT ? mix(mix(dye, 0x808080, 0.45F), 0, 0.2F) : mix(mix(dye, 0x404040, 0.5F), 0, 0.55F));
    }

    /** A fully charged arrow's tones: the head's highlight, dye and shadow, then the lit shaft's light, dye and nock. */
    public static int[] litArrow(int dye) {
        return new int[] {mix(dye, 0xFFFFFF, 0.4F), dye, mix(dye, 0, 0.4F), mix(dye, 0xFFFFFF, 0.25F), dye, mix(dye, 0, 0.4F)};
    }

    private static int mix(int rgb, int with, float amount) {
        int mixed = 0;
        for (int shift = 0; shift < 24; shift += 8)
            mixed |= Math.round((rgb >> shift & 0xFF) * (1 - amount) + (with >> shift & 0xFF) * amount) << shift;
        return mixed;
    }
}
