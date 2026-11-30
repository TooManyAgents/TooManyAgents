package toomanyagents;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;
//? if >=1.21.11
import net.minecraft.server.permissions.Permissions;
//? if >=26.2 {
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
//?}

/** Small game calls whose form differs between Minecraft versions, each the same in effect on all of them. */
public final class Compat {
    private Compat() {}

    /** Swings e's hand as an attack with what it holds, seen by players tracking it. */
    public static void swing(LivingEntity e, InteractionHand hand) {
        //? if >=1.21.11 {
        e.swing(hand, e.getItemInHand(hand).getAttackAnimation(), false);
        //?} else
        //e.swing(hand);
    }

    /** Whether the hand swings for this result. */
    public static boolean swings(InteractionResult result) {
        //? if >=1.21.2 {
        return result instanceof InteractionResult.Success success && success.shouldSwing();
        //?} else
        //return result.shouldSwing();
    }

    /** Shows message to the player, above the hotbar when overlay, or in chat. */
    public static void tell(Player player, Component message, boolean overlay) {
        //? if >=26.1 {
        if (overlay) player.sendOverlayMessage(message);
        else player.sendSystemMessage(message);
        //?} else
        //player.displayClientMessage(message, overlay);
    }

    /** The selected hotbar slot, 0 to 8. */
    public static int selectedSlot(Inventory inventory) {
        //? if >=1.21.5 {
        return inventory.getSelectedSlot();
        //?} else
        //return inventory.selected;
    }

    /** Selects a hotbar slot, 0 to 8. */
    public static void select(Inventory inventory, int slot) {
        //? if >=1.21.5 {
        inventory.setSelectedSlot(slot);
        //?} else
        //inventory.selected = slot;
    }

    /** Whether the player may use gamemaster commands (permission level 2). */
    public static boolean gamemaster(Player player) {
        //? if >=1.21.11 {
        return player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        //?} else
        //return player.hasPermissions(2);
    }

    /** Credits player with hurting target for the next ticks, for drops and experience only a player earns. */
    public static void hurtBy(LivingEntity target, Player player, int ticks) {
        //? if >=1.21.5 {
        target.setLastHurtByPlayer(player, ticks);
        //?} else {
        /*target.setLastHurtByPlayer(player);
        target.lastHurtByPlayerTime = ticks;
        *///?}
    }

    /** Puts command in the chat box when clicked. */
    public static ClickEvent suggest(String command) {
        //? if >=1.21.5 {
        return new ClickEvent.SuggestCommand(command);
        //?} else
        //return new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, command);
    }

    /** Runs command when clicked. */
    public static ClickEvent run(String command) {
        //? if >=1.21.5 {
        return new ClickEvent.RunCommand(command);
        //?} else
        //return new ClickEvent(ClickEvent.Action.RUN_COMMAND, command);
    }

    /** Shows text on hover. */
    public static HoverEvent showText(Component text) {
        //? if >=1.21.5 {
        return new HoverEvent.ShowText(text);
        //?} else
        //return new HoverEvent(HoverEvent.Action.SHOW_TEXT, text);
    }

    /** The level the player is in. */
    public static ServerLevel level(ServerPlayer player) {
        //? if >=1.21.6 {
        return player.level();
        //?} else
        //return player.serverLevel();
    }

    /** The chunk's position as one number, as chunk sets and saves key it. */
    public static long key(ChunkPos chunk) {
        //? if >=26.1 {
        return chunk.pack();
        //?} else
        //return chunk.toLong();
    }

    /** The chunk at a position from key. */
    public static ChunkPos chunk(long key) {
        //? if >=26.1 {
        return ChunkPos.unpack(key);
        //?} else
        //return new ChunkPos(key);
    }

    /** The chunk that holds pos. */
    public static ChunkPos chunk(BlockPos pos) {
        //? if >=26.1 {
        return ChunkPos.containing(pos);
        //?} else
        //return new ChunkPos(pos);
    }

    /** A new entity of type, not yet in the level, in peaceful too; null when the type makes none. */
    public static @Nullable Entity create(EntityType<?> type, Level level) {
        //? if >=26.2 {
        return type.create(level, new EntitySpawnRequest(EntitySpawnReason.COMMAND, true));
        //?} else
        //return type.create(level);
    }
}
