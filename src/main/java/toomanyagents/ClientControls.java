package toomanyagents;

import toomanyagents.ui.AgentChatScreen;
import toomanyagents.ui.AgentInventoryScreen;
import toomanyagents.ui.TooManyAgentsSettingsScreen;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.commands.Commands;
import net.minecraft.world.phys.Vec3;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import toomanyagents.ui.Keys;
//? if >=26.3 {
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.ClientLevel;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDLVideo;
//?} else
//import org.lwjgl.glfw.GLFW;

/** Native client entry points. All screen and framebuffer access runs on the client thread. */
public final class ClientControls {
    private final Supplier<AgentService> service;
    private final AgentMentions mentions;
    private Calls calls;
    private final toomanyagents.ui.InventoryAgents inventoryAgents;
    private final toomanyagents.ui.SurveyMode survey;
    private final KeyMapping chatKey = new KeyMapping("Open chat interface", KeyConflictContext.IN_GAME,
        InputConstants.Type.KEYBOARD, InputConstants.KEY_G, Keys.CATEGORY);
    private boolean openInventoryOnTick;
    private String openChatOnTick, answerOnTick;
    private String selectedAgent;
    private CompletableFuture<JsonObject> pendingScreenshot;
    private InputConstants.Key heldButton;
    private int heldTicks;

    public ClientControls(IEventBus modBus, Supplier<AgentService> service) {
        this.service = service;
        mentions = new AgentMentions(service);
        modBus.addListener(this::registerKeys);
        //? if >=26.4 {
        modBus.addListener((net.neoforged.neoforge.registries.RegisterEvent event) -> {
            event.register(net.minecraft.client.core.registries.ClientRegistries.CONDITIONAL_ITEM_MODEL_PROPERTY_TYPE,
                net.minecraft.resources.Identifier.fromNamespaceAndPath("too_many_agents", "linked"), () -> LinkedStation.CODEC);
            event.register(net.minecraft.client.core.registries.ClientRegistries.ITEM_TINT_SOURCE_TYPE,
                net.minecraft.resources.Identifier.fromNamespaceAndPath("too_many_agents", "project"), () -> projectTint);
        });
        //?} else if >=1.21.4 {
        /*modBus.addListener((net.neoforged.neoforge.client.event.RegisterConditionalItemModelPropertyEvent event) ->
            event.register(net.minecraft.resources.Identifier.fromNamespaceAndPath("too_many_agents", "linked"), LinkedStation.CODEC));
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.ItemTintSources event) ->
            event.register(net.minecraft.resources.Identifier.fromNamespaceAndPath("too_many_agents", "project"), projectTint));
        *///?} else {
        /*modBus.addListener((net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event) -> event.enqueueWork(() ->
            net.minecraft.client.renderer.item.ItemProperties.register(toomanyagents.stations.Stations.STATION_ITEM.get(),
                net.minecraft.resources.Identifier.fromNamespaceAndPath("too_many_agents", "linked"),
                (stack, level, entity, seed) -> {
                    var station = stack.get(toomanyagents.stations.Stations.STATION_DATA.get());
                    return station != null && !station.projectId().isEmpty() ? 1 : 0;
                })));
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item event) ->
            event.register((stack, tint) -> {
                var project = tint == 0 ? stationProject(stack) : null;
                return project == null ? 0xFFFFFFFF : 0xFF000000 | ProjectColor.worldRgb(project.color());
            }, toomanyagents.stations.Stations.STATION_ITEM.get()));
        *///?}
        Contained.listen(RegisterClientCommandsEvent.class, this::registerCommands);
        Contained.listen(ClientTickEvent.Post.class, this::tick);
        //? if <26.1
        //Contained.listen(PlayerInteractEvent.EntityInteractSpecific.class, this::interactSpecific);
        Contained.listen(PlayerInteractEvent.EntityInteract.class, this::interact);
        Contained.listen(net.neoforged.neoforge.event.entity.player.AttackEntityEvent.class, event -> otherAgent(event.getEntity(), event.getTarget(), true));
        Contained.listen(PlayerInteractEvent.RightClickBlock.class, this::interactBlock);
        Contained.listen(RenderFrameEvent.Post.class, this::frame);
        Contained.listen(net.neoforged.neoforge.event.entity.player.ItemTooltipEvent.class, this::stationTooltip);
        Contained.listen(net.neoforged.neoforge.client.event.ScreenEvent.Init.Post.class, DevelopmentClient::pauseMenu);
        inventoryAgents = new toomanyagents.ui.InventoryAgents(() -> service.get(), id -> selectedAgent = id, chatKey);
        toomanyagents.ui.HudHint.register();
        survey = new toomanyagents.ui.SurveyMode(() -> service.get());
        //? if <26.3
        //toomanyagents.ui.LateOverlays.register();
        toomanyagents.ui.ContainedDraw.register();
        toomanyagents.ui.AgentPortraits.register();
        var nameTags = new toomanyagents.ui.AgentNameTags(() -> {
            var agents = service.get();
            if (agents == null) return java.util.Map.of();
            var others = agents.others();
            if (others.isEmpty()) return agents.nameTags();
            var tags = new java.util.HashMap<>(others);
            tags.putAll(agents.nameTags());
            return tags;
        });
        new toomanyagents.ui.BlockLabels(modBus, id -> {
            var project = projectLabel(id);
            return project == null ? "" : project.name();
        });
        new toomanyagents.ui.BowPicker(modBus, () -> service.get());
        toomanyagents.ui.BowModel.register(modBus);
        var avatars = new toomanyagents.ui.AgentAvatars(modBus, () -> service.get());
        new toomanyagents.ui.AgentLocator(modBus, () -> service.get(), avatars, nameTags);
        calls = new Calls(modBus, service, mentions);
        new AgentReplies(service, calls);
        new Dictation(modBus, service, mentions, calls);
        new toomanyagents.ui.AgentKey(modBus, () -> service.get(), avatars, id -> openChatOnTick = id);
        new toomanyagents.ui.BowCasting(modBus, () -> service.get(), this::managed);
        toomanyagents.ui.SpawnGhost.register();
        toomanyagents.ui.SpawnStar.register(modBus);
        new toomanyagents.ui.UnownedBodiesPrompt(service);
    }

    //? if >=1.21.4 {
    /** Whether a station item is linked to a project, which picks its item model. */
    private record LinkedStation() implements net.minecraft.client.renderer.item.properties.conditional.ConditionalItemModelProperty {
        static final com.mojang.serialization.MapCodec<LinkedStation> CODEC = com.mojang.serialization.MapCodec.unit(new LinkedStation());

        @Override public boolean get(net.minecraft.world.item.ItemStack stack, ClientLevel level,
                                     net.minecraft.world.entity.LivingEntity owner, int seed,
                                     net.minecraft.world.item.ItemDisplayContext context) {
            var station = stack.get(toomanyagents.stations.Stations.STATION_DATA.get());
            return station != null && !station.projectId().isEmpty();
        }

        @Override public com.mojang.serialization.MapCodec<LinkedStation> type() { return CODEC; }
    }

    /** A station item's tint: its project's color. */
    private final class ProjectTint implements net.minecraft.client.color.item.ItemTintSource {
        @Override public int calculate(net.minecraft.world.item.ItemStack stack, ClientLevel level,
                                       net.minecraft.world.entity.LivingEntity owner) {
            var project = stationProject(stack);
            return project == null ? 0xFFFFFFFF : 0xFF000000 | ProjectColor.worldRgb(project.color());
        }

        @Override public com.mojang.serialization.MapCodec<ProjectTint> type() { return projectTint; }
    }

    private final com.mojang.serialization.MapCodec<ProjectTint> projectTint = com.mojang.serialization.MapCodec.unit(ProjectTint::new);
    //?}

    /** A station item stores its project id; show that project's current name and color. */
    private void stationTooltip(net.neoforged.neoforge.event.entity.player.ItemTooltipEvent event) {
        var station = event.getItemStack().get(toomanyagents.stations.Stations.STATION_DATA.get());
        if (station == null || station.projectId().isEmpty()) return;
        var project = stationProject(event.getItemStack());
        if (project != null) {
            event.getToolTip().add(Component.literal(project.name()).withColor(ProjectColor.rgb(project.color())));
        } else {
            event.getToolTip().add(Component.literal("Unknown project").withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        }
    }

    private AgentService.ProjectLabel stationProject(net.minecraft.world.item.ItemStack stack) {
        var station = stack.get(toomanyagents.stations.Stations.STATION_DATA.get());
        return station == null ? null : projectLabel(station.projectId());
    }

    private AgentService.ProjectLabel projectLabel(String id) {
        var agents = service.get();
        return agents == null || id.isBlank() ? null : agents.projectLabel(id);
    }

    private void registerKeys(RegisterKeyMappingsEvent event) {
        //? if >=1.21.9
        event.registerCategory(Keys.CATEGORY);
        event.register(chatKey);
    }

    private void registerCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("agents").executes(context -> {
            // ChatScreen closes after command dispatch; wait until it has finished.
            openInventoryOnTick = true;
            return 1;
        }).then(Commands.literal("open").then(Commands.argument("agent", StringArgumentType.word())
            .executes(context -> {
                openChatOnTick = StringArgumentType.getString(context, "agent");
                return 1;
            })))
        // What the buttons on an agent's line in chat run.
        .then(Commands.literal("read").then(Commands.argument("agent", StringArgumentType.word())
            .executes(context -> {
                var agents = service.get();
                if (agents != null) agents.markRead(StringArgumentType.getString(context, "agent"), 0);
                return 1;
            })))
        .then(Commands.literal("answer").then(Commands.argument("agent", StringArgumentType.word())
            .executes(context -> {
                answerOnTick = StringArgumentType.getString(context, "agent");
                return 1;
            })))
        .then(Commands.literal("pick").then(Commands.argument("agent", StringArgumentType.word())
            .then(Commands.argument("choice", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0))
            .then(Commands.argument("request", StringArgumentType.greedyString())
            .executes(context -> {
                var agents = service.get();
                String agent = StringArgumentType.getString(context, "agent");
                // Other is written in the agent's composer.
                if (agents != null && toomanyagents.ui.AgentChatLines.pick(agents, agent, StringArgumentType.getString(context, "request"),
                    com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "choice"))) answerOnTick = agent;
                return 1;
            }))))));
    }

    /** Why this world has no agents yet: its host hasn't answered, or runs no version with guests. Null once it has. */
    private static String unavailable() {
        if (TooManyAgentsClient.inWorld()) return null;
        var client = Minecraft.getInstance();
        // A host on another version, or a world without the mod, has no channel for this client's agents.
        if (client.level != null && !client.hasSingleplayerServer() && !GuestLink.connected())
            return (client.getCurrentServer() != null && !client.getCurrentServer().isLan() ? "This server" : "This world")
                + " doesn't run this version of Too Many Agents.";
        return "Connecting to " + toomanyagents.ui.Players.hostsWorld() + "…";
    }

    private void tick(ClientTickEvent.Post event) {
        var client = Minecraft.getInstance();
        DevelopmentClient.tick(service.get(), inventoryAgents);
        DevelopmentWindow.pace(recording != null);
        if (heldButton != null && --heldTicks <= 0) { KeyMapping.set(heldButton, false); heldButton = null; }
        if (openChatOnTick != null || answerOnTick != null) {
            // A button on an agent's line in chat answers in its composer, over the world; anything else opens the chat in full.
            boolean answer = openChatOnTick == null;
            String id = answer ? answerOnTick : openChatOnTick;
            openChatOnTick = answerOnTick = null;
            var agents = service.get();
            if (agents != null && TooManyAgentsClient.inWorld() && client.level != null && !"unavailable".equals(agents.snapshot(id).get("status").getAsString())) {
                selectedAgent = id;
                if (answer) inventoryAgents.answer(id);
                else inventoryAgents.openStandalone(id);
            }
        }
        String archived = AgentChatScreen.archived;
        if (archived != null) {
            AgentChatScreen.archived = null;
            if (archived.equals(selectedAgent)) selectedAgent = null;
            inventoryAgents.forget(archived);
            var agents = service.get();
            if (agents != null) {
                if (inventoryAgents.standalone()) inventoryAgents.openStandalone(null);
                else openInventory();
            }
            else client.gui.setScreen(null);
        }
        while (chatKey.consumeClick()) {
            if (client.gui.screen() != null) continue;
            var agents = service.get();
            if (agents == null || client.level == null) continue;
            String waiting = unavailable();
            if (waiting != null) { Compat.tell(client.player, Component.literal(waiting), true); continue; }
            var selected = selectedAgent == null ? new JsonObject() : agents.snapshot(selectedAgent);
            boolean hidden = JsonState.text(selected, "bodyState").equals("removed")
                || JsonState.text(selected, "conversation").equals("archived");
            if (hidden) selectedAgent = null;
            boolean available = selectedAgent != null && !"unavailable".equals(selected.get("status").getAsString());
            inventoryAgents.openStandalone(available ? selectedAgent : null);
        }
        if (client.level == null) selectedAgent = null;
        if (openInventoryOnTick) {
            openInventoryOnTick = false;
            var agents = service.get();
            if (agents != null && TooManyAgentsClient.inWorld() && client.level != null) {
                openInventory();
            } else if (client.player != null) {
                String waiting = unavailable();
                Compat.tell(client.player, Component.literal(waiting != null ? waiting : "Agents aren't ready yet."), false);
            }
        }
    }

    private void openInventory() {
        var client = Minecraft.getInstance();
        if (client.player != null && TooManyAgentsClient.inWorld())
            client.gui.setScreen(new net.minecraft.client.gui.screens.inventory.InventoryScreen(client.player));
    }

    /** Using a station, project block or ward opens its screen here; the server refuses vanilla use (Stations.opensScreen). */
    private void interactBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!event.getLevel().isClientSide() || !toomanyagents.stations.Stations.opensScreen(event)) return;
        event.setCancellationResult(InteractionResult.SUCCESS);event.setCanceled(true);
        var client=Minecraft.getInstance();
        if(event.getHand()!=InteractionHand.MAIN_HAND || event.getEntity()!=client.player) return;
        String waiting=unavailable();
        if(waiting!=null) Compat.tell(client.player, Component.literal(waiting), true);
        else if(service.get()!=null) openBlock(event.getPos());
    }

    private void openBlock(net.minecraft.core.BlockPos pos) {
        var client=Minecraft.getInstance();var agents=service.get();
        var block=client.level.getBlockEntity(pos);
        String dimension=client.level.dimension().identifier().toString();
        if(client.level.getBlockState(pos).getBlock() instanceof toomanyagents.wards.GuardianWardBlock) {
            var row=JsonState.array(JsonState.obj(agents.projects(),"world"),"wards").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(r -> { var w=toomanyagents.wards.Wards.Ward.of(r); return w.dimension().equals(dimension) && w.pos().equals(pos); }).findFirst();
            // Anyone may change it.
            row.ifPresent(r -> client.gui.setScreen(new toomanyagents.ui.WardScreen(agents,r)));
        }
        else if(block instanceof toomanyagents.stations.StationBlockEntity station)
            toomanyagents.ui.BlockScreen.open(agents,pos,dimension,station.station().id());
        else if(block instanceof toomanyagents.stations.ProjectBlockEntity)
            toomanyagents.ui.BlockScreen.open(agents,pos,dimension,"");
        else throw new IllegalArgumentException("No station or project block at that position.");
    }

    // Clicking your own agent's body opens its chat; sneaking, its inventory, or just the composer for an agent without one.
    // A click that changes how the body looks opens nothing (AgentRules.restyles).
    // The server refuses what the click would do to a mob (AgentRules.register).
    //? if <26.1 {
    /*private void interactSpecific(PlayerInteractEvent.EntityInteractSpecific event) {
        String agent = event.getLevel().isClientSide() ? managed(event.getTarget()) : null;
        if (agent == null) return;
        event.setCancellationResult(InteractionResult.SUCCESS);
        event.setCanceled(true);
        if (!AgentRules.restyles(event, event.getTarget())) openChat(event, agent);
    }
    *///?}

    private void interact(PlayerInteractEvent.EntityInteract event) {
        if (!event.getLevel().isClientSide()) return;
        String agent = managed(event.getTarget());
        if (agent == null) {
            if (event.getHand() == InteractionHand.MAIN_HAND) otherAgent(event.getEntity(), event.getTarget(), false);
            return;
        }
        event.setCancellationResult(InteractionResult.SUCCESS);
        event.setCanceled(true);
        if (!AgentRules.restyles(event, event.getTarget())) openChat(event, agent);
    }

    private String managed(Entity entity) {
        var agents = service.get();
        return agents == null ? null : agents.findByBody(entity.getUUID());
    }

    // When a hit last said whose an agent is, by body, so fighting one doesn't repeat it on every swing.
    private final java.util.Map<java.util.UUID, Long> hitSaid = new java.util.HashMap<>();

    /** Another player's agent only says whose it is; the click or hit goes on as it would for any mob. */
    private void otherAgent(net.minecraft.world.entity.player.Player player, Entity entity, boolean hit) {
        var client = Minecraft.getInstance();
        var agents = service.get();
        if (agents == null || player != client.player) return;
        var body = entity.getUUID();
        var tag = agents.others().get(body);
        if (tag == null) return;
        long now = System.currentTimeMillis();
        if (hit) {
            hitSaid.values().removeIf(said -> now - said >= 10_000);
            if (hitSaid.putIfAbsent(body, now) != null) return;
        }
        var other = tag.other();
        String whose = other == null ? tag.title() : other.who() + "'s agent";
        String line = tag.name() + " is " + whose + ".";
        if (!hit && other != null && other.takesMessages()) {
            String mention = mentions.mention(body);
            if (mention != null) line += " Type " + mention + " in chat to talk to it.";
        }
        Compat.tell(client.player, Component.literal(line), true);
    }

    private void openChat(PlayerInteractEvent event, String agent) {
        if (!event.getLevel().isClientSide() || event.getHand() != InteractionHand.MAIN_HAND) return;
        toomanyagents.ui.BowCasting.disarm();
        var client = Minecraft.getInstance();
        var agents = service.get();
        if (agents != null && event.getEntity() == client.player && TooManyAgentsClient.inWorld()) {
            selectedAgent = agent;
            if (client.gui.screen() != null) return;
            if (client.player.isShiftKeyDown()) inventoryAgents.sneakClick(agent);
            else inventoryAgents.openStandalone(agent);
        }
    }

    /** Local diagnostics used to inspect real rendered screens; never submits an agent prompt. */
    public CompletableFuture<JsonObject> inspect(JsonObject request) {
        String action = request.get("action").getAsString();
        String agentId = request.has("agentId") ? request.get("agentId").getAsString() : null;
        var result = new CompletableFuture<JsonObject>();
        var client = Minecraft.getInstance();
        client.execute(() -> {
            if (result.isDone()) return;
            try {
                if ("screenshot".equals(action)) {
                    if (pendingScreenshot != null && !pendingScreenshot.isDone()) {
                        throw new IllegalStateException("A screenshot is already pending");
                    }
                    pendingScreenshot = result;
                    return;
                }
                if ("widgets".equals(action)) {
                    result.complete(widgets());
                    return;
                }
                if (action.startsWith("development_")) {
                    if (!DevelopmentClient.enabled()) throw new IllegalStateException("This game is not managed by tools/dev");
                    result.complete(switch (action) {
                        case "development_status" -> DevelopmentClient.snapshot();
                        case "development_reload" -> DevelopmentClient.requestReload();
                        case "development_shutdown" -> DevelopmentClient.shutdown(request, inventoryAgents);
                        default -> throw new IllegalArgumentException("Unknown development action");
                    });
                    return;
                }
                if ("dev_open_world".equals(action)) {
                    if(!DevelopmentWorld.ENABLED || client.getSingleplayerServer()!=null || !(client.gui.screen() instanceof TitleScreen))
                        throw new IllegalStateException("Opening a test world requires the development title screen");
                    DevelopmentClient.open(JsonState.text(request,"name"), request.has("seed") ? request.get("seed").getAsLong() : null,
                        request.has("plain") && request.get("plain").getAsBoolean());
                    result.complete(new JsonObject());
                    return;
                }
                if ("dev_join".equals(action)) {
                    // The disconnected screen is where a guest lands when its host closes the world.
                    if (!DevelopmentWorld.ENABLED || client.level != null || !(client.gui.screen() instanceof TitleScreen
                        || client.gui.screen() instanceof net.minecraft.client.gui.screens.DisconnectedScreen))
                        throw new IllegalStateException("Joining a test world requires the development title screen");
                    // Loopback only: a test client joins another test client on this computer.
                    int port = request.get("port").getAsInt();
                    // A scripted join skips the trust warning unless it asks to see it.
                    toomanyagents.ui.TrustWarning.acceptNext = !(request.has("warn") && request.get("warn").getAsBoolean());
                    net.minecraft.client.gui.screens.ConnectScreen.startConnecting(client.gui.screen(), client,
                        net.minecraft.client.multiplayer.resolver.ServerAddress.parseString("127.0.0.1:" + port),
                        new net.minecraft.client.multiplayer.ServerData("Test world", "127.0.0.1:" + port,
                            net.minecraft.client.multiplayer.ServerData.Type.OTHER), false, null);
                    result.complete(new JsonObject());
                    return;
                }
                if ("dev_respawn".equals(action)) {
                    if (!DevelopmentWorld.ENABLED || client.player == null) throw new IllegalStateException("Not in a test world");
                    client.player.respawn();
                    client.gui.setScreen(null);
                    result.complete(new JsonObject());
                    return;
                }
                if ("dev_disconnect".equals(action)) {
                    if (!DevelopmentWorld.ENABLED || client.level == null || client.hasSingleplayerServer())
                        throw new IllegalStateException("Not in a joined test world");
                    leave(client, new ProgressScreen(true));
                    client.gui.setScreen(new TitleScreen());
                    result.complete(new JsonObject());
                    return;
                }
                var agents = service.get();
                boolean setupScreen = client.gui.screen() instanceof TooManyAgentsSettingsScreen || client.gui.screen() instanceof toomanyagents.ui.DownloadPrompt
                    || client.gui.screen() instanceof toomanyagents.ui.UpdateScreen;
                boolean setupInput = DevelopmentWorld.ENABLED && client.level == null && client.getSingleplayerServer() == null
                    && (action.equals("bb_setup") || setupScreen && java.util.Set.of("click","hover","text","key","close","scroll").contains(action));
                if (!setupInput && (agents == null || !TooManyAgentsClient.inWorld() || client.level == null)) {
                    throw new IllegalStateException("Open a local singleplayer world first");
                }
                switch (action) {
                    case "station", "project_block", "ward" -> {
                        var server=client.getSingleplayerServer();
                        if(!DevelopmentWorld.ENABLED || server==null || !server.getWorldPath(LevelResource.ROOT)
                            .toAbsolutePath().normalize().getFileName().toString().equals(DevelopmentWorld.NAME))
                            throw new IllegalStateException("Development controls require the exact development world");
                        net.minecraft.core.BlockPos pos;
                        if(request.has("pos")) {
                            var xyz=request.getAsJsonArray("pos");pos=new net.minecraft.core.BlockPos(xyz.get(0).getAsInt(),xyz.get(1).getAsInt(),xyz.get(2).getAsInt());
                        } else if(request.has("x")) pos=blockPos(request);
                        else if(action.equals("station")) {
                            var row=toomanyagents.ui.StationScreen.find(agents,request.has("id")?JsonState.text(request,"id"):JsonState.text(request,"name"));
                            if(!JsonState.text(row,"dimension").equals(client.level.dimension().identifier().toString()))throw new IllegalArgumentException("Station is in another dimension.");
                            var xyz=row.getAsJsonArray("pos");pos=new net.minecraft.core.BlockPos(xyz.get(0).getAsInt(),xyz.get(1).getAsInt(),xyz.get(2).getAsInt());
                        } else throw new IllegalArgumentException("A project block or ward is identified by pos:[x,y,z].");
                        var block=client.level.getBlockEntity(pos);
                        if(action.equals("station") && !(block instanceof toomanyagents.stations.StationBlockEntity)
                            || action.equals("project_block") && !(block instanceof toomanyagents.stations.ProjectBlockEntity)
                            || action.equals("ward") && !(client.level.getBlockState(pos).getBlock() instanceof toomanyagents.wards.GuardianWardBlock))
                            throw new IllegalArgumentException("The requested block is not loaded at that position.");
                        openBlock(pos);
                    }
                    case "bb_setup" -> client.gui.setScreen(TooManyAgentsSettingsScreen.open(client.gui.screen()));
                    case "usage" -> {
                        agents.usage(JsonState.text(request,"hostId"), JsonState.text(request,"providerId")).whenComplete((value, failure) -> {
                            if (failure != null) result.completeExceptionally(failure);
                            else result.complete(value);
                        });
                        return;
                    }
                    case "machines" -> {
                        agents.machines().whenComplete((value, failure) -> {
                            if (failure != null) result.completeExceptionally(failure);
                            else result.complete(value);
                        });
                        return;
                    }
                    case "dev_switch_world" -> {
                        var server = client.getSingleplayerServer();
                        if (server == null) throw new IllegalStateException("World switching requires a hosted world");
                        String current = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString();
                        if (!DevelopmentWorld.ENABLED || (!current.equals(DevelopmentWorld.NAME) && !current.equals(DevelopmentWorld.OTHER_NAME)))
                            throw new IllegalStateException("World switching requires one of the two development worlds");
                        String next = current.equals(DevelopmentWorld.NAME) ? DevelopmentWorld.OTHER_NAME : DevelopmentWorld.NAME;
                        leave(client, new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                        client.gui.setScreen(new TitleScreen());
                        DevelopmentClient.open(next, null, false);
                    }
                    case "dev_open_lan" -> {
                        var server = client.getSingleplayerServer();
                        if (server == null) throw new IllegalStateException("Opening to LAN requires a hosted world");
                        String world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString();
                        if (!DevelopmentWorld.ENABLED || !DevelopmentWorld.guarded(world))
                            throw new IllegalStateException("Opening to LAN requires a development world");
                        // Test clients have no Minecraft account for the host to verify.
                        server.setUsesAuthentication(false);
                        //? if >=26.3 {
                        if (!server.isPublished() && !server.publishServer(net.minecraft.server.MinecraftServer.MultiplayerScope.LAN, request.has("cheats") && request.get("cheats").getAsBoolean(), request.get("port").getAsInt()))
                        //?} else
                        //if (!server.isPublished() && !server.publishServer(client.gameMode.getPlayerMode(), request.has("cheats") && request.get("cheats").getAsBoolean(), request.get("port").getAsInt()))
                            throw new IllegalStateException("Could not open the world to LAN");
                    }
                    case "screens" -> { result.complete(toomanyagents.screens.ScreenDiagnostics.status()); return; }
                    case "agent_key" -> { result.complete(toomanyagents.ui.AgentKey.diagnostics()); return; }
                    case "locator" -> { result.complete(toomanyagents.ui.AgentLocator.diagnostics()); return; }
                    case "vanilla_chat" -> client.gui.setScreen(new ChatScreen(""/*? if >=1.21.9 {*/, false/*?}*/));
                    case "mod_settings" -> client.gui.setScreen(TooManyAgentsSettingsScreen.open(null));
                    case "archive_view" -> client.gui.setScreen(new toomanyagents.ui.ArchiveScreen(agents, toomanyagents.ui.SettingsFormScreen.backTo(null)));
                    case "inventory" -> {
                        if (agentId == null || agentId.isBlank()) throw new IllegalArgumentException("agentId is required");
                        AgentInventoryScreen.open(agents, agentId, null).whenComplete((unused, failure) -> {
                            if (failure != null) result.completeExceptionally(failure);
                            else { var opened = new JsonObject(); opened.addProperty("requested", true); result.complete(opened); }
                        });
                        return;
                    }
                    case "survey" -> {
                        boolean on = request.has("on") ? request.get("on").getAsBoolean() : !survey.on();
                        survey.setOn(on);
                    }
                    case "dev_drag", "dev_chat", "dev_pause", "dev_resume", "dev_leave", "dev_gui_scale", "dev_window_size", "dev_focus", "dev_key", "dev_input_state", "dev_inventory_click", "dev_look", "dev_press", "dev_drop", "dev_command", "dev_aim", "dev_mouse", "dev_mouse_move", "dev_scroll", "dev_char", "dev_quit", "dev_hide_gui", "dev_render_distance", "dev_record", "dev_call", "dev_call_state", "dev_call_clip", "dev_call_audio" -> {
                        var server = client.getSingleplayerServer();
                        // A test client that joined another's world goes by the name its host reports.
                        String developmentWorld = server == null ? JsonState.text(TooManyAgentsClient.worldInfo(), "name") : server.getWorldPath(LevelResource.ROOT)
                            .toAbsolutePath().normalize().getFileName().toString();
                        if (!DevelopmentWorld.ENABLED || !(developmentWorld.equals(DevelopmentWorld.NAME)
                            || java.util.List.of("dev_leave", "dev_pause", "dev_resume", "dev_hide_gui", "dev_window_size", "dev_render_distance", "dev_record").contains(action) && DevelopmentWorld.guarded(developmentWorld))) {
                            throw new IllegalStateException("Development controls require the exact development world");
                        }
                        if (action.equals("dev_chat")) {
                            if (request.has("modernFont")) TooManyAgentsClientSettings.get().setModernChatFont(request.get("modernFont").getAsBoolean());
                            var preview = new AgentChatScreen(agents, "preview");
                            preview.preview(request.getAsJsonObject("fixture"), java.nio.file.Path.of(request.get("folder").getAsString()),
                                request.has("expanded") && request.get("expanded").getAsBoolean());
                            inventoryAgents.showPreview(preview, request.getAsJsonObject("updates"));
                        }
                        else if (action.equals("dev_drag")) {
                            var screen=client.gui.screen();
                            if (!(screen instanceof AgentChatScreen)) throw new IllegalStateException("Open a standalone chat first");
                            double x=request.get("x").getAsDouble(), y=request.get("y").getAsDouble();
                            double endX=request.get("endX").getAsDouble(), endY=request.get("endY").getAsDouble();
                            if(!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(endX) || !Double.isFinite(endY))
                                throw new IllegalArgumentException("Invalid drag");
                            //? if >=26.3 {
                            var left = new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0);
                            screen.mouseClicked(new MouseButtonEvent(x, y, left), false);
                            screen.mouseDragged(new MouseButtonEvent(endX, endY, left), endX-x, endY-y);
                            screen.mouseReleased(new MouseButtonEvent(endX, endY, left));
                            //?} else {
                            /*screen.mouseClicked(x,y,0);
                            screen.mouseDragged(endX,endY,0,endX-x,endY-y);
                            screen.mouseReleased(endX,endY,0);
                            *///?}
                        }
                        else if (action.equals("dev_drop")) {
                            if (!(client.gui.screen() instanceof toomanyagents.ui.AgentWorkspaceScreen || client.gui.screen() instanceof AgentChatScreen))
                                throw new IllegalStateException("Open an agent chat before dropping test files");
                            var files = request.getAsJsonArray("paths");
                            if (files == null || files.isEmpty() || files.size() > 8) throw new IllegalArgumentException("Drop between 1 and 8 test files");
                            var gameDir = FMLPaths.GAMEDIR.get().toRealPath();
                            var scratchFolder = gameDir.getParent().resolve("scratch");
                            var scratch = Files.isDirectory(scratchFolder) ? scratchFolder.toRealPath() : null;
                            var paths = new java.util.ArrayList<java.nio.file.Path>();
                            for (var file : files) {
                                var path = java.nio.file.Path.of(file.getAsString()).toRealPath();
                                if ((!path.startsWith(gameDir) && (scratch == null || !path.startsWith(scratch))) || !Files.isRegularFile(path))
                                    throw new IllegalArgumentException("Drop only files from the test run or scratch folder");
                                paths.add(path);
                            }
                            client.gui.screen().onFilesDrop(paths);
                        }
                        else if (action.equals("dev_input_state")) {
                            var input = new JsonObject();
                            //? if >=26.3 {
                            input.addProperty("leftCommand", InputConstants.isKeyDown(Keys.KEY_LSUPER));
                            input.addProperty("rightCommand", InputConstants.isKeyDown(Keys.KEY_RSUPER));
                            //?} else {
                            /*long window = client.getWindow().handle();
                            input.addProperty("leftCommand", GLFW.glfwGetKey(window, GLFW.GLFW_KEY_LEFT_SUPER) == InputConstants.PRESS);
                            input.addProperty("rightCommand", GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_SUPER) == InputConstants.PRESS);
                            *///?}
                            input.addProperty("narrator", client.options.narrator().get().toString());
                            input.addProperty("inKeyDispatch", KeyboardModifiers.CURRENT.get() != null);
                            //? if >=26.3 {
                            try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
                                var cursorX = stack.mallocFloat(1); var cursorY = stack.mallocFloat(1);
                                SDLMouse.SDL_GetMouseState(cursorX, cursorY);
                                input.addProperty("cursorX", (double) cursorX.get(0)); input.addProperty("cursorY", (double) cursorY.get(0));
                            }
                            //?} else {
                            /*double[] cursorX = new double[1], cursorY = new double[1];
                            GLFW.glfwGetCursorPos(window, cursorX, cursorY);
                            input.addProperty("cursorX", cursorX[0]); input.addProperty("cursorY", cursorY[0]);
                            *///?}
                            input.addProperty("mouseGrabbed", client.mouseHandler.isMouseGrabbed());
                            input.addProperty("handlerX", client.mouseHandler.xpos); input.addProperty("handlerY", client.mouseHandler.ypos);
                            result.complete(input);
                            return;
                        }
                        else if (action.equals("dev_focus")) {
                            if (request.has("active")) {
                                // Exercise the native focus callback without taking over the user's desktop.
                                //? if >=26.3 {
                                client.getWindow().onFocus(request.get("active").getAsBoolean());
                                //?} else
                                //client.setWindowActive(request.get("active").getAsBoolean());
                                if (client.isWindowActive()) client.mouseHandler.grabMouse();
                            } else {
                                //? if >=26.3 {
                                SDLVideo.SDL_RaiseWindow(client.getWindow().handle());
                                //?} else
                                //GLFW.glfwFocusWindow(client.getWindow().handle());
                            }
                        }
                        else if (action.equals("dev_window_size")) {
                            int width = request.get("width").getAsInt(), height = request.get("height").getAsInt();
                            if (width < 640 || width > 2560 || height < 480 || height > 1600) throw new IllegalArgumentException("Use a window between 640×480 and 2560×1600");
                            client.getWindow().setWindowed(width, height);
                            //? if >=26.3 {
                            // Resize the GUI now, not at SDL's later resize event: a frame between would draw the old layout in the new window.
                            client.framebufferSizeChanged();
                            //?}
                        }
                        else if (action.equals("dev_render_distance")) {
                            int chunks = request.get("chunks").getAsInt();
                            if (chunks < 2 || chunks > 32) throw new IllegalArgumentException("Use a render distance between 2 and 32 chunks");
                            client.options.renderDistance().set(chunks);
                        }
                        else if (action.equals("dev_inventory_click")) {
                            if (!(client.gui.screen() instanceof AgentInventoryScreen || client.gui.screen() instanceof toomanyagents.ui.BlockScreen))
                                throw new IllegalStateException("Open an agent or station item inventory first");
                            var menu=client.player.containerMenu;
                            int slot = request.get("slot").getAsInt();
                            if (slot != -999 && (slot < 0 || slot >= menu.slots.size())) throw new IllegalArgumentException("Invalid slot");
                            var click = net.minecraft.world.inventory.ContainerInput.valueOf(request.get("click").getAsString());
                            //? if >=26.3 {
                            client.gameMode.handleContainerInput(menu.containerId, slot, request.get("button").getAsInt(), click, client.player);
                            //?} else
                            //client.gameMode.handleInventoryMouseClick(menu.containerId, slot, request.get("button").getAsInt(), click, client.player);
                        }
                        else if (action.equals("dev_key")) {
                            int key = Keys.glfwKey(request.get("key").getAsInt());
                            //? if >=26.3 {
                            if (key < 0) throw new IllegalArgumentException("Invalid key");
                            //?} else
                            //if (key < InputConstants.KEY_SPACE || key > GLFW.GLFW_KEY_LAST) throw new IllegalArgumentException("Invalid key");
                            long window = client.getWindow().handle();
                            int modifiers = Keys.glfwModifiers(request.has("modifiers") ? request.get("modifiers").getAsInt() : 0);
                            String phase = request.has("phase") ? request.get("phase").getAsString() : "click";
                            //? if >=26.3 {
                            var event = new KeyEvent(key, Keys.keycode(key, modifiers), modifiers/*? if >=26.4 {*/, phase.equals("repeat")/*?}*/);
                            // "repeat" is what a held key sends while it stays down.
                            if (phase.equals("repeat")) client.keyboardHandler.keyPress(window, InputConstants.REPEAT, event);
                            else {
                                if (!phase.equals("release")) client.keyboardHandler.keyPress(window, InputConstants.PRESS, event);
                                if (!phase.equals("press")) client.keyboardHandler.keyPress(window, InputConstants.RELEASE, event);
                            }
                            //?} else {
                            /*// "repeat" is what a held key sends while it stays down.
                            if (phase.equals("repeat")) client.keyboardHandler.keyPress(window, key, 0, InputConstants.REPEAT, modifiers);
                            else {
                                if (!phase.equals("release")) client.keyboardHandler.keyPress(window, key, 0, InputConstants.PRESS, modifiers);
                                if (!phase.equals("press")) client.keyboardHandler.keyPress(window, key, 0, InputConstants.RELEASE, modifiers);
                            }
                            *///?}
                        }
                        else if (action.equals("dev_command") || action.equals("dev_aim") || action.equals("dev_mouse") || action.equals("dev_mouse_move") || action.equals("dev_scroll") || action.equals("dev_char")) {
                            result.complete(toomanyagents.screens.ScreenDiagnostics.develop(action, request));
                            return;
                        }
                        // Talking: start or stop with an agent, read how things stand, or play a WAV in as the microphone (no path
                        // restores the microphone).
                        else if (action.equals("dev_call")) calls.devToggle(agentId);
                        else if (action.equals("dev_call_state")) { result.complete(calls.devState()); return; }
                        else if (action.equals("dev_call_clip")) toomanyagents.audio.VoiceAudio.get().testClip(request.has("path") ? java.nio.file.Path.of(request.get("path").getAsString()) : null);
                        // The sound alone, without a call: silent plays voices into memory instead of the speakers, mic sets
                        // the Microphone setting, master the game's master volume, run turns the microphone and speakers on or
                        // off, play is a WAV for a voice distance blocks ahead of you (3) at volume, access what macOS seems to say of the microphone (0 never asked,
                        // 2 denied, 3 allowed, -1 as it is), and download fetches the echo cancellation library.
                        else if (action.equals("dev_call_audio")) calls.devAudio(request);
                        else if (action.equals("dev_look")) client.player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, Vec3.atBottomCenterOf(blockPos(request).above()));
                        else if (action.equals("dev_press")) {
                            // Drives the attack/use key mappings the way a mouse button does, for survey click checks.
                            int button = request.get("button").getAsInt();
                            if (button != 0 && button != 1) throw new IllegalArgumentException("Button must be 0 (attack) or 1 (use)");
                            if (heldButton != null) KeyMapping.set(heldButton, false);
                            heldButton = (button == 0 ? client.options.keyAttack : client.options.keyUse).getKey();
                            heldTicks = request.has("ticks") ? Math.clamp(request.get("ticks").getAsInt(), 1, 100) : 2;
                            KeyMapping.set(heldButton, true);
                            KeyMapping.click(heldButton);
                        }
                        else if (action.equals("dev_gui_scale")) {
                            int scale = request.get("scale").getAsInt();
                            int maximum = client.getWindow().calculateScale(0, client.isEnforceUnicode());
                            if (scale < 0 || scale > maximum) throw new IllegalArgumentException("GUI scale must be 0 (Auto) or 1-" + maximum);
                            client.options.guiScale().set(scale);
                            //? if >=26.3 {
                            client.resizeGui();
                            //?} else
                            //client.resizeDisplay();
                        }
                        else if (action.equals("dev_pause")) client.gui.setScreen(new PauseScreen(true));
                        // F1, for clean recordings.
                        //? if >=26.3 {
                        else if (action.equals("dev_hide_gui")) { if (client.gui.hud.isHidden() != request.get("hidden").getAsBoolean()) client.gui.hud.toggle(); }
                        //?} else {
                        /*else if (action.equals("dev_hide_gui")) client.options.hideGui = request.get("hidden").getAsBoolean();
                        *///?}
                        // Saves rendered frames into a folder, named by milliseconds since the start, until stopped.
                        else if (action.equals("dev_record")) {
                            recording = request.has("dir") ? java.nio.file.Path.of(JsonState.text(request, "dir")) : null;
                            recordEveryMs = request.has("fps") ? 1000 / Math.clamp(request.get("fps").getAsInt(), 1, 60) : 33;
                            recordStart = System.currentTimeMillis();
                            recordLast = 0;
                        }
                        // Quit Game and Cmd+Q both end here; the game disconnects and saves on its way out.
                        else if (action.equals("dev_quit")) client.stop();
                        else if (action.equals("dev_leave")) {
                            // Follow the singleplayer PauseScreen disconnect lifecycle, including saving.
                            leave(client, new GenericMessageScreen(Component.translatable("menu.savingLevel")));
                            client.gui.setScreen(new TitleScreen());
                        }
                        else {
                            if (!(client.gui.screen() instanceof PauseScreen)) throw new IllegalStateException("The vanilla pause screen is not open");
                            client.gui.setScreen(null);
                        }
                    }
                    case "spawn" -> inventoryAgents.newAgent(toomanyagents.ui.InventoryAgents.projectSettings(request.has("projectId") ? request.get("projectId").getAsString() : ""));
                    case "list" -> openInventory();
                    case "chat" -> {
                        if (agentId == null || agentId.isBlank()) throw new IllegalArgumentException("agentId is required");
                        selectedAgent = agentId;
                        inventoryAgents.openStandalone(agentId);
                    }
                    default -> throw new IllegalArgumentException("Unknown screen action: " + action);
                }
                var reply = new JsonObject();
                reply.addProperty("screen", client.gui.screen() == null ? "game" : client.gui.screen().getClass().getSimpleName());
                reply.addProperty("gamePaused", client.isPaused());
                result.complete(reply);
            } catch (Exception failure) {
                result.completeExceptionally(failure);
            }
        });
        return result.orTimeout(5, TimeUnit.SECONDS);
    }

    /** Exercise only the mod's native screens through their real widget event handlers. */
    public CompletableFuture<JsonObject> input(JsonObject request) {
        var result = new CompletableFuture<JsonObject>();
        Minecraft.getInstance().execute(() -> {
            if (result.isDone()) return;
            try {
                Screen screen = Minecraft.getInstance().gui.screen();
                // Reopening a test world with a pack's dimensions first asks to confirm its experimental settings, or shows a pack's failure to load.
                boolean worldPrompt = DevelopmentWorld.ENABLED && (screen instanceof net.minecraft.client.gui.screens.BackupConfirmScreen
                    || screen instanceof net.minecraft.client.gui.screens.DatapackLoadFailureScreen);
                if (!ours(screen) && !inventoryAgents.supports(screen) && !worldPrompt) throw new IllegalStateException("Open a Too Many Agents screen first");
                switch (request.get("action").getAsString()) {
                    case "click" -> {
                        double x = request.get("x").getAsDouble();
                        double y = request.get("y").getAsDouble();
                        // The tools send GLFW button numbers on every version.
                        int button = Keys.glfwButton(request.has("button") ? request.get("button").getAsInt() : 0);
                        if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0 || y < 0 || x >= screen.width || y >= screen.height) {
                            throw new IllegalArgumentException("Click coordinates must be inside the GUI-scaled screen bounds");
                        }
                        // Container screens find the slot under Minecraft's own cursor, not the event's position.
                        //? if >=26.4
                        moveCursor(x, y);
                        //? if >=26.3 {
                        var event = new MouseButtonEvent(x, y, new MouseButtonInfo(button, 0));
                        var before = new ScreenEvent.MouseButtonPressed.Pre(screen, event, false);
                        NeoForge.EVENT_BUS.post(before);
                        if (!before.isCanceled()) screen.mouseClicked(event, false);
                        var released = new ScreenEvent.MouseButtonReleased.Pre(screen, event);
                        NeoForge.EVENT_BUS.post(released);
                        if (!released.isCanceled()) screen.mouseReleased(event);
                        //?} else {
                        /*var before = new ScreenEvent.MouseButtonPressed.Pre(screen, x, y, button);
                        NeoForge.EVENT_BUS.post(before);
                        if (!before.isCanceled()) screen.mouseClicked(x, y, button);
                        var released = new ScreenEvent.MouseButtonReleased.Pre(screen, x, y, button);
                        NeoForge.EVENT_BUS.post(released);
                        if (!released.isCanceled()) screen.mouseReleased(x, y, button);
                        *///?}
                    }
                    case "drag" -> {
                        double x = request.get("x").getAsDouble(), y = request.get("y").getAsDouble();
                        double endX = request.get("endX").getAsDouble(), endY = request.get("endY").getAsDouble();
                        for (double value : new double[] {x, y, endX, endY}) if (!Double.isFinite(value)) throw new IllegalArgumentException("Invalid drag");
                        //? if >=26.3 {
                        var left = new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0);
                        var pressed = new MouseButtonEvent(x, y, left);
                        //? if >=26.4
                        moveCursor(x, y);
                        var before = new ScreenEvent.MouseButtonPressed.Pre(screen, pressed, false);
                        NeoForge.EVENT_BUS.post(before);
                        if (!before.isCanceled()) screen.mouseClicked(pressed, false);
                        var end = new MouseButtonEvent(endX, endY, left);
                        //? if >=26.4
                        moveCursor(endX, endY);
                        var dragged = new ScreenEvent.MouseDragged.Pre(screen, end, endX - x, endY - y);
                        NeoForge.EVENT_BUS.post(dragged);
                        if (!dragged.isCanceled()) screen.mouseDragged(end, endX - x, endY - y);
                        var released = new ScreenEvent.MouseButtonReleased.Pre(screen, end);
                        NeoForge.EVENT_BUS.post(released);
                        if (!released.isCanceled()) screen.mouseReleased(end);
                        //?} else {
                        /*var before = new ScreenEvent.MouseButtonPressed.Pre(screen, x, y, 0);
                        NeoForge.EVENT_BUS.post(before);
                        if (!before.isCanceled()) screen.mouseClicked(x, y, 0);
                        var dragged = new ScreenEvent.MouseDragged.Pre(screen, endX, endY, 0, endX - x, endY - y);
                        NeoForge.EVENT_BUS.post(dragged);
                        if (!dragged.isCanceled()) screen.mouseDragged(endX, endY, 0, endX - x, endY - y);
                        var released = new ScreenEvent.MouseButtonReleased.Pre(screen, endX, endY, 0);
                        NeoForge.EVENT_BUS.post(released);
                        if (!released.isCanceled()) screen.mouseReleased(endX, endY, 0);
                        *///?}
                    }
                    case "hover" -> {
                        double x = request.get("x").getAsDouble(), y = request.get("y").getAsDouble();
                        if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0 || y < 0 || x >= screen.width || y >= screen.height) {
                            throw new IllegalArgumentException("Hover coordinates must be inside the GUI-scaled screen bounds");
                        }
                        moveCursor(x, y);
                    }
                    case "text" -> {
                        var inputScreen = inventoryAgents.inputScreen(screen);
                        String value = request.get("text").getAsString();
                        boolean append = request.has("append") && request.get("append").getAsBoolean();
                        if (inputScreen.getFocused() instanceof net.minecraft.client.gui.components.MultiLineEditBox multiline) {
                            if (!multiline.active) throw new IllegalStateException("The focused field is not editable");
                            multiline.setValue((append ? multiline.getValue() : "") + value);
                            break;
                        }
                        if ((inputScreen instanceof toomanyagents.ui.AgentChatScreen || inputScreen instanceof toomanyagents.ui.SettingsFormScreen) && !(inputScreen.getFocused() instanceof EditBox)) {
                            // The chat's composer and a settings form's body search take typed characters through the screen, not as a focused child.
                            //? if >=26.3 {
                            value.chars().forEach(c -> inputScreen.charTyped(new CharacterEvent(c)));
                            //?} else
                            //value.chars().forEach(c -> inputScreen.charTyped((char) c, 0));
                            break;
                        }
                        if (!(inputScreen.getFocused() instanceof EditBox edit)) {
                            throw new IllegalStateException("Focus a text field first");
                        }
                        if (!edit.canConsumeInput()) throw new IllegalStateException("The focused field is not editable");
                        if (!append) {
                            edit.moveCursorToEnd(false);
                            edit.setHighlightPos(0);
                        }
                        edit.insertText(value);
                    }
                    case "key" -> {
                        int key = Keys.glfwKey(request.get("key").getAsInt());
                        int modifiers = Keys.glfwModifiers(request.has("modifiers") ? request.get("modifiers").getAsInt() : 0);
                        //? if >=26.3 {
                        if (key < 0) throw new IllegalArgumentException("Invalid key");
                        var event = new KeyEvent(key, Keys.keycode(key, modifiers), modifiers/*? if >=26.4 {*/, false/*?}*/);
                        var before = new ScreenEvent.KeyPressed.Pre(screen, event);
                        NeoForge.EVENT_BUS.post(before);
                        if (!before.isCanceled()) screen.keyPressed(event);
                        screen.keyReleased(event);
                        //?} else {
                        /*var before = new ScreenEvent.KeyPressed.Pre(screen, key, 0, modifiers);
                        NeoForge.EVENT_BUS.post(before);
                        if (!before.isCanceled()) screen.keyPressed(key, 0, modifiers);
                        screen.keyReleased(key, 0, modifiers);
                        *///?}
                    }
                    case "close" -> screen.onClose();
                    case "scroll" -> {
                        double x = request.get("x").getAsDouble(), y = request.get("y").getAsDouble();
                        double delta = request.get("delta").getAsDouble();
                        double horizontal = request.has("horizontal") ? request.get("horizontal").getAsDouble() : 0;
                        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(delta) || !Double.isFinite(horizontal)) throw new IllegalArgumentException("Invalid scroll");
                        var before = new ScreenEvent.MouseScrolled.Pre(screen, x, y, horizontal, delta);
                        NeoForge.EVENT_BUS.post(before);
                        if (!before.isCanceled()) screen.mouseScrolled(x,y,horizontal,delta);
                    }
                    default -> throw new IllegalArgumentException("Unknown input action");
                }
                result.complete(widgets());
            } catch (Exception failure) {
                result.completeExceptionally(failure);
            }
        });
        return result.orTimeout(5, TimeUnit.SECONDS);
    }

    private static net.minecraft.core.BlockPos blockPos(JsonObject request) {
        return new net.minecraft.core.BlockPos(request.get("x").getAsInt(), request.get("y").getAsInt(), request.get("z").getAsInt());
    }

    /** Leaves the world for screen, as the pause screen's Disconnect does. */
    private static void leave(Minecraft client, Screen screen) {
        client.level.disconnect(/*? if >=26.3 {*/ ClientLevel.DEFAULT_QUIT_MESSAGE /*?}*/);
        client.disconnect(screen, false);
    }

    /** Moves Minecraft's own cursor to a point in GUI-scaled coordinates. */
    private static void moveCursor(double x, double y) {
        var client = Minecraft.getInstance();
        // Keyboard navigation hides what the mouse points at until the mouse moves, as this does.
        //? if >=26.4
        if (!client.getLastInputType().isMouse()) client.setLastInputType(net.minecraft.client.InputType.MOUSE);
        var window = client.getWindow();
        var mouse = client.mouseHandler;
        mouse.xpos = x * window.getScreenWidth() / window.getGuiScaledWidth();
        mouse.ypos = y * window.getScreenHeight() / window.getGuiScaledHeight();
    }

    private static boolean ours(Screen screen) {
        return DevelopmentWorld.ENABLED && screen instanceof toomanyagents.ui.UpdateScreen
            || screen instanceof toomanyagents.ui.DownloadPrompt || screen instanceof toomanyagents.ui.SettingsFormScreen || screen instanceof toomanyagents.ui.UnownedBodiesPrompt.Prompt || screen instanceof toomanyagents.ui.BlockScreen || screen instanceof toomanyagents.ui.WardScreen || screen instanceof AgentChatScreen
            || screen instanceof toomanyagents.ui.TrustWarning || screen instanceof toomanyagents.screens.ScreenGui
            || screen instanceof AgentInventoryScreen || screen instanceof ChatScreen || screen instanceof KeyBindsScreen;
    }

    private JsonObject widgets() {
        var client = Minecraft.getInstance();
        var screen = client.gui.screen();
        var reply = new JsonObject();
        reply.addProperty("screen", screen == null ? "game" : screen.getClass().getSimpleName());
        if(DevelopmentWorld.ENABLED)reply.add("chatImageResources",AgentChatScreen.imageResources());
        reply.addProperty("selectedAgent", selectedAgent);
        reply.addProperty("gamePaused", client.isPaused());
        reply.addProperty("windowActive", client.isWindowActive());
        reply.addProperty("mouseX", client.mouseHandler.xpos * client.getWindow().getGuiScaledWidth() / client.getWindow().getScreenWidth());
        reply.addProperty("mouseY", client.mouseHandler.ypos * client.getWindow().getGuiScaledHeight() / client.getWindow().getScreenHeight());
        reply.addProperty("guiScale", client.options.guiScale().get());
        reply.addProperty("chatKey", chatKey.saveString());
        reply.add("survey", survey.diagnostics());
        if (screen instanceof ChatScreen) reply.add("mentions", mentions.diagnostics(screen));
        if (screen instanceof AgentChatScreen chat) {
            reply.add("composer", chat.composerDiagnostics());
        }
        if (screen instanceof toomanyagents.ui.BlockScreen block) reply.add("stationItems",block.diagnostics());
        if (screen instanceof AgentInventoryScreen inventory) reply.add("inventory", inventory.inventoryState());
        if (screen instanceof toomanyagents.ui.DownloadPrompt || screen instanceof TooManyAgentsSettingsScreen || screen instanceof toomanyagents.ui.AgentWorkspaceScreen) reply.add("bbSetup", JsonState.object("state", BbSetup.get().view()).get("state"));
        if (inventoryAgents.supports(screen)) reply.add("inventoryAgents", inventoryAgents.diagnostics());
        reply.addProperty("width", client.getWindow().getGuiScaledWidth());
        reply.addProperty("height", client.getWindow().getGuiScaledHeight());
        var children = new JsonArray();
        if (ours(screen) || screen instanceof PauseScreen || inventoryAgents.supports(screen)) {
            for (var widget : allWidgets(screen)) {
                var item = new JsonObject();
                item.addProperty("index", children.size());
                item.addProperty("type", widget.getClass().getSimpleName());
                item.addProperty("label", widget.getMessage().getString());
                item.addProperty("x", widget.getX());
                item.addProperty("y", widget.getY());
                item.addProperty("width", widget.getWidth());
                item.addProperty("height", widget.getHeight());
                item.addProperty("active", widget.active);
                item.addProperty("visible", widget.visible);
                item.addProperty("focused", widget.isFocused());
                if (widget instanceof EditBox edit) item.addProperty("text", edit.getValue());
                if (widget instanceof net.minecraft.client.gui.components.MultiLineEditBox edit) item.addProperty("text", edit.getValue());
                children.add(item);
            }
        }
        reply.add("widgets", children);
        return reply;
    }

    private static java.util.List<AbstractWidget> allWidgets(ContainerEventHandler parent) {
        var widgets = new java.util.ArrayList<AbstractWidget>();
        for (GuiEventListener child : parent.children()) {
            if (child instanceof AbstractWidget widget) widgets.add(widget);
            if (child instanceof ContainerEventHandler container) widgets.addAll(allWidgets(container));
        }
        return widgets;
    }

    private void frame(RenderFrameEvent.Post event) {
        record();
        var result = pendingScreenshot;
        if (result == null) return;
        pendingScreenshot = null;
        if (result.isDone()) return;
        var client = Minecraft.getInstance();
        var reply = new JsonObject();
        var path = FMLPaths.GAMEDIR.get().resolve("too-many-agents/screen.png").toAbsolutePath();
        reply.addProperty("path", path.toString());
        reply.addProperty("guiWidth", client.getWindow().getGuiScaledWidth());
        reply.addProperty("guiHeight", client.getWindow().getGuiScaledHeight());
        reply.addProperty("capturedAtMs", System.currentTimeMillis());
        reply.addProperty("screen", client.gui.screen() == null ? "game" : client.gui.screen().getClass().getSimpleName());
        try {
            //? if >=1.21.5 {
            Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> save(image, path, reply, result));
            //?} else
            //save(Screenshot.takeScreenshot(client.getMainRenderTarget()), path, reply, result);
        } catch (Exception failure) {
            result.completeExceptionally(failure);
        }
    }

    // A development recording: where its frames go, and its pace. Frames that would queue behind slow writes are skipped.
    private java.nio.file.Path recording;
    private long recordStart, recordLast, recordEveryMs;
    private final java.util.concurrent.atomic.AtomicInteger recordWriting = new java.util.concurrent.atomic.AtomicInteger();

    private void record() {
        var dir = recording;
        long now = System.currentTimeMillis() - recordStart;
        if (dir == null || now - recordLast < recordEveryMs || recordWriting.get() > 12) return;
        recordLast = now;
        recordWriting.incrementAndGet();
        var path = dir.resolve(String.format("%09d.png", now));
        java.util.function.Consumer<com.mojang.blaze3d.platform.NativeImage> write = image -> net.minecraft.util.Util.ioPool().execute(() -> {
            try (image) { Files.createDirectories(dir); image.writeToFile(path); }
            catch (Exception ignored) {}
            finally { recordWriting.decrementAndGet(); }
        });
        try {
            //? if >=1.21.5 {
            Screenshot.takeScreenshot(Minecraft.getInstance().gameRenderer.mainRenderTarget(), write);
            //?} else
            //write.accept(Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget()));
        } catch (RuntimeException failed) { recordWriting.decrementAndGet(); }
    }

    private static void save(com.mojang.blaze3d.platform.NativeImage image, java.nio.file.Path path, JsonObject reply, CompletableFuture<JsonObject> result) {
        reply.addProperty("width", image.getWidth());
        reply.addProperty("height", image.getHeight());
        // Encoding a full-size PNG takes a tenth of a second, so it's written off the render thread, as vanilla's screenshots are.
        net.minecraft.util.Util.ioPool().execute(() -> {
            try (image) {
                Files.createDirectories(path.getParent());
                image.writeToFile(path);
                result.complete(reply);
            } catch (Exception failure) {
                result.completeExceptionally(failure);
            }
        });
    }
}
