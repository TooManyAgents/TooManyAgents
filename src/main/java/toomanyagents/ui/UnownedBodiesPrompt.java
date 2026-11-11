package toomanyagents.ui;

import com.google.gson.JsonObject;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Bodies with no agent records on this computer stay frozen until the user decides. Asks once each time a world
 * opens, when the player is in game.
 */
public final class UnownedBodiesPrompt {
    private final Supplier<? extends AgentUiAccess> access;
    /** The world session last asked about. */
    private String asked = "";

    public UnownedBodiesPrompt(Supplier<? extends AgentUiAccess> access) {
        this.access = access;
        NeoForge.EVENT_BUS.addListener(this::tick);
    }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        if (client.screen != null || client.player == null || client.player.tickCount % 20 != 0) return;
        var current = access.get();
        if (current == null) return;
        var world = AgentModels.object(current.projects(), "world");
        String session = AgentModels.text(world, "session");
        int count = world.has("unownedBodies") ? world.get("unownedBodies").getAsInt() : 0;
        if (session.isEmpty() || session.equals(asked) || count == 0) return;
        asked = session;
        String bodies = count == 1 ? "1 agent in this world has" : count + " agents in this world have";
        client.setScreen(new Prompt(remove -> {
            client.setScreen(null);
            if (!remove) return;
            var request = new JsonObject();
            request.addProperty("operation", "world-remove-unowned");
            current.projectCommand(request).whenComplete((done, error) -> client.execute(() -> {
                if (error != null && client.player != null)
                    client.player.displayClientMessage(Component.literal(AgentModels.error(error)), false);
            }));
        }, Component.literal("Agents without records"),
            Component.literal(bodies + " no records on this computer. Remove them and their inventories? Until then they stay frozen."),
            Component.literal("Remove"), Component.literal("Not now")));
    }

    /** Its own type, so development controls can drive it without reaching vanilla confirmations. */
    public static final class Prompt extends ConfirmScreen {
        Prompt(it.unimi.dsi.fastutil.booleans.BooleanConsumer callback, Component title, Component message, Component yes, Component no) {
            super(callback, title, message, yes, no);
        }

        /** World commands are rejected while paused, and the bodies are frozen anyway. */
        @Override public boolean isPauseScreen() { return false; }
    }
}
