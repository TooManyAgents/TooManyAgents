package toomanyagents.stations;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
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

/**
 * Summons agents with a provider, picked in the inventory like a bundle's item, into a project dipped from a project block.
 * Drawn like a bow; see the client's BowCasting for what holding it charges.
 */
public final class SummoningBow extends Item {
    /** BB's provider ids, as its ACP plugin checks custom agent ids. */
    private static final java.util.regex.Pattern PROVIDER_ID = java.util.regex.Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");
    private static final int COOLDOWN = 20;
    /** Ticks to draw it fully, quicker than a vanilla bow. A release before then shoots nothing. */
    public static final int DRAW = 12;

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

    SummoningBow(Properties properties) {
        // Reaches agents a little past arm's length, to hit them or open their chat.
        super(properties.attributes(ItemAttributeModifiers.builder().add(Attributes.ENTITY_INTERACTION_RANGE,
            new AttributeModifier(ResourceLocation.fromNamespaceAndPath("too_many_agents", "summoning_bow_reach"), 2, AttributeModifier.Operation.ADD_VALUE),
            EquipmentSlotGroup.MAINHAND).build().withTooltip(false)));
    }

    public static Settings settings(ItemStack stack) {
        var settings = stack.get(Stations.BOW_DATA.get());
        return settings == null ? Settings.BLANK : settings;
    }

    /** The bow's mark: none for BB's default provider, then one per ProviderMarks name, then the generic mark. */
    public static int mark(ItemStack stack) {
        String provider = settings(stack).providerId();
        return provider.isEmpty() ? -1 : toomanyagents.ProviderMarks.order(provider);
    }

    /** Server: picks a provider for the bow in an inventory slot. */
    public static void pickProvider(ItemStack stack, String providerId) {
        // Any well-formed id: a guest's providers are in its own BB, which the host can't see.
        if (stack.getItem() instanceof SummoningBow && (providerId.isEmpty() || PROVIDER_ID.matcher(providerId).matches()))
            stack.set(Stations.BOW_DATA.get(), settings(stack).withProvider(providerId));
    }

    /** Server: casts the bow in the player's hand, unless it isn't one or is cooling down. The orb carries the spawn request to where it lands. */
    public static void cast(ServerPlayer caster, InteractionHand hand, String spawn) {
        var stack = caster.getItemInHand(hand);
        if (!(stack.getItem() instanceof SummoningBow) || caster.getCooldowns().isOnCooldown(stack.getItem())) return;
        var bow = settings(stack);
        // A bow without a project casts into this world, in the world project's white.
        caster.level().addFreshEntity(new SummoningOrb(caster, ProjectColor.worldRgb(bow.hasProject() ? bow.color() : "white"), spawn));
        caster.getCooldowns().addCooldown(stack.getItem(), COOLDOWN);
        caster.level().playSound(null, caster.getX(), caster.getEyeY(), caster.getZ(), SoundEvents.ARROW_SHOOT, SoundSource.PLAYERS, 0.8F, 1.2F);
        caster.level().playSound(null, caster.getX(), caster.getEyeY(), caster.getZ(), SoundEvents.ILLUSIONER_CAST_SPELL, SoundSource.PLAYERS, 0.45F, 1.6F);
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
                player.displayClientMessage(net.minecraft.network.chat.Component.literal(Stations.refusal(server.getServer(), holder, block.owner(), "project block", "")), true);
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
    @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        player.startUsingItem(hand);
        return InteractionResultHolder.consume(player.getItemInHand(hand));
    }

    @Override public int getUseDuration(ItemStack stack, LivingEntity entity) { return 72000; }

    @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.BOW; }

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
            stack.set(Stations.BOW_DATA.get(), new Settings(settings.providerId(), settings.projectRef(), projectId, color));
    }

    @Override public Optional<TooltipComponent> getTooltipImage(ItemStack stack) { return Optional.of(settings(stack)); }

    /**
     * The model's layers: 0 the bow, string and shaft, then the arrowhead's light, dye and dark tones, a mark and its chain
     * per provider, then the charge on the shaft in the same three tones.
     */
    private static final int HEAD = 1, MARKS = 4, CHARGE = MARKS + toomanyagents.ProviderMarks.NAMES.size() + 1;

    /** Which of the model's layers a bow with this mark (see mark) shows: its own provider's mark, and everything else. */
    public static boolean shows(int mark, int layer) {
        return layer < MARKS || layer >= CHARGE || layer - MARKS == mark;
    }

    /** Whether a layer is a mark and its chain, which swing while the bow is held. */
    public static boolean swings(int layer) { return layer >= MARKS && layer < CHARGE; }

    /** The arrowhead and the charge along the shaft are shaded from the project's dye: a highlight, the dye, a shadow. */
    public static int tint(ItemStack stack, int layer) {
        int tone = layer >= CHARGE ? layer - CHARGE : layer >= HEAD && layer < MARKS ? layer - HEAD : -1;
        if (tone < 0) return -1;
        var settings = settings(stack);
        int dye = ProjectColor.worldRgb(settings.hasProject() ? settings.color() : "white");
        return 0xFF000000 | (tone == 0 ? mix(dye, 0xFFFFFF, 0.4F) : tone == 1 ? dye : mix(dye, 0, 0.4F));
    }

    private static int mix(int rgb, int with, float amount) {
        int mixed = 0;
        for (int shift = 0; shift < 24; shift += 8)
            mixed |= Math.round((rgb >> shift & 0xFF) * (1 - amount) + (with >> shift & 0xFF) * amount) << shift;
        return mixed;
    }
}
