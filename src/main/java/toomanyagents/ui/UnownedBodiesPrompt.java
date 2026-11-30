package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * This player's bodies with no agent records on this computer stay frozen until they decide. Asks once each time a world
 * opens, when the player is in game.
 */
public final class UnownedBodiesPrompt {
    private final Supplier<? extends AgentUiAccess> access;
    /** The world session last asked about. */
    private String asked = "";

    public UnownedBodiesPrompt(Supplier<? extends AgentUiAccess> access) {
        this.access = access;
        toomanyagents.Contained.listen(ClientTickEvent.Post.class, this::tick);
    }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        if (client.gui.screen() != null || client.player == null || client.player.tickCount % 20 != 0) return;
        var current = access.get();
        if (current == null) return;
        var world = AgentModels.object(current.projects(), "world");
        String session = AgentModels.text(world, "session");
        int count = world.has("unownedBodies") ? world.get("unownedBodies").getAsInt() : 0;
        if (session.isEmpty() || session.equals(asked) || count == 0) return;
        asked = session;
        // Only ever this player's own agents: other players' bodies are never offered.
        String message = (count == 1 ? "1 of your agents" : count + " of your agents") + " in "
            + (Players.guest() ? Players.hostsWorld() : "this world") + (count == 1 ? " has" : " have")
            + " no records on this computer. They stay frozen until removed, and removing them destroys what they carry.";
        client.gui.setScreen(new Prompt(remove -> {
            client.gui.setScreen(null);
            if (!remove) return;
            var request = new JsonObject();
            request.addProperty("operation", "world-remove-unowned");
            current.projectCommand(request).whenComplete((done, error) -> client.execute(() -> {
                if (error == null) return;
                com.mojang.logging.LogUtils.getLogger().warn("Could not remove agents without records", error);
                if (client.player != null) toomanyagents.Compat.tell(client.player, Component.literal("Could not remove those agents."), true);
            }));
        }, Component.literal("Agents without records"),
            Component.literal(message),
            Component.literal("Remove"), Component.literal("Not now")));
    }

    /** Its own type, so development controls can drive it without reaching vanilla confirmations. */
    public static final class Prompt extends ConfirmScreen {
        Prompt(it.unimi.dsi.fastutil.booleans.BooleanConsumer callback, Component title, Component message, Component yes, Component no) {
            super(callback, title, message, yes, no);
        }

        /** World commands are rejected while paused, and the bodies are frozen anyway. */
        @Override public boolean isPauseScreen() { return false; }

        /** Keeping them comes first, as Escape does: removal is never the first choice. */
        //? if >=26.3 {
        @Override protected void addButtons(net.minecraft.client.gui.layouts.LinearLayout buttons) {
            noButton = buttons.addChild(net.minecraft.client.gui.components.Button.builder(noButtonComponent, button -> callback.accept(false)).build());
            yesButton = buttons.addChild(net.minecraft.client.gui.components.Button.builder(yesButtonComponent, button -> callback.accept(true)).build());
        }
        //?} else {
        /*@Override protected void addButtons(int y) {
            addExitButton(net.minecraft.client.gui.components.Button.builder(noButton, button -> callback.accept(false)).bounds(width / 2 - 155, y, 150, 20).build());
            addExitButton(net.minecraft.client.gui.components.Button.builder(yesButton, button -> callback.accept(true)).bounds(width / 2 - 155 + 160, y, 150, 20).build());
        }
        *///?}
    }
}
