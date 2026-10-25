package toomanyagents.ui;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import toomanyagents.ProjectColor;
import toomanyagents.StarterAgents;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * The quick key (` by default) + right-click a block: a new agent stands there. The composer sits where vanilla's chat
 * box does. Settings start from the project's BB defaults and switch with the project; behaviors start from the player's.
 */
public final class SpawnScreen extends Screen {
    private static final int MARGIN = 4;
    private static final Map<String, Entity> GHOSTS = new HashMap<>();

    private final AgentUiAccess access;
    private final BlockPos target;
    private String name, body = StarterAgents.body(), projectId, providerId = "", permissionMode = "";
    private boolean worktree, worktreeAvailable;
    private final AgentModels models = new AgentModels();
    private JsonObject catalog = new JsonObject(), defaults = new JsonObject();
    private final List<String> bodies = new ArrayList<>();
    private Composer.Behaviors behaviors;
    private int version;
    private boolean loading, sending;
    private String status = "";
    private ChatInput input;
    private Composer composer;

    private SpawnScreen(AgentUiAccess access, BlockPos target) {
        super(Component.literal("New agent"));
        this.access = access;
        this.target = target;
        var taken = new HashSet<String>();
        for (var agent : access.worldAgents()) taken.add(AgentModels.text(agent.getAsJsonObject(), "name"));
        name = StarterAgents.name(taken);
        String last = TooManyAgentsClientSettings.get().spawnProject();
        projectId = projects().stream().anyMatch(project -> id(project).equals(last)) ? last : worldProjectId();
        selectProject(projectId);
    }

    /** Opens on the block the player is looking at, within the same reach the server uses to place the body. */
    public static boolean open(AgentUiAccess access) {
        var client = Minecraft.getInstance();
        if (client.player == null || client.level == null || !AgentModels.bbConnected(access)) return false;
        var target = target();
        if (target == null) return false;
        client.setScreen(new SpawnScreen(access, target));
        return true;
    }

    /** Where a body would stand: on top of the block the player looks at. */
    private static BlockPos target() {
        var client = Minecraft.getInstance();
        if (client.player == null) return null;
        float partial = client.getTimer().getGameTimeDeltaPartialTick(true);
        return client.player.pick(64, partial, false) instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK ? hit.getBlockPos().above() : null;
    }

    /** While the quick key is held, the spot a right-click would spawn on. */
    private static BlockPos hinted() {
        var client = Minecraft.getInstance();
        var access = AgentQuickCard.spawnAccess();
        return client.screen == null && client.level != null && access != null && AgentModels.bbConnected(access) ? target() : null;
    }

    public static void register() {
        NeoForge.EVENT_BUS.addListener(SpawnScreen::renderGhost);
        // The hotbar, hearts and chat would show through the composer; this screen replaces them while open.
        NeoForge.EVENT_BUS.addListener((RenderGuiEvent.Pre event) -> { if (Minecraft.getInstance().screen instanceof SpawnScreen) event.setCanceled(true); });
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        String text = input == null ? "" : input.getValue();
        boolean typing = composer != null && composer.typing;
        // The input wraps at the width it is made with, so it is remade when the screen resizes.
        input = new ChatInput(font, MARGIN + 2, 0, width - 2 * MARGIN - 80).bare();
        input.setValue(text);
        composer = composer(input);
        if (typing) composer.startTyping();
    }

    private Composer composer(ChatInput input) {
        var project = new Composer.Control("P", GLFW.GLFW_KEY_P, "Project")
            .label(() -> projectName(project()))
            .mark(Composer.Mark.PROJECT, () -> String.format("%06X", ProjectColor.rgb(ProjectColor.of(project()))))
            .options(() -> {
                var result = new ArrayList<Composer.Option>();
                for (var row : projects()) result.add(new Composer.Option(id(row), projectName(row), 0xFF000000 | ProjectColor.rgb(ProjectColor.of(row)), false, id(row).equals(projectId)));
                return result;
            }, value -> { if (!value.equals(projectId)) selectProject(value); });
        var worktree = new Composer.Control("W", GLFW.GLFW_KEY_W, "Worktree").label(() -> "Worktree")
            .shown(() -> worktreeAvailable && !worldProject()).toggle(() -> this.worktree, () -> this.worktree = !this.worktree);
        var approvals = new Composer.Control("A", GLFW.GLFW_KEY_A, "Approvals").locked(() -> loading)
            .label(() -> permissionMode.isBlank() ? "Approvals" : AgentModels.permissionLabel(permissionMode))
            .options(() -> AgentModels.permissionModes(provider()).stream().map(mode -> new Composer.Option(mode, AgentModels.permissionLabel(mode), 0,
                mode.equals(AgentModels.text(defaults, "permissionMode")), mode.equals(permissionMode))).toList(), value -> permissionMode = value);
        var provider = new Composer.Control("H", GLFW.GLFW_KEY_H, "Provider").locked(() -> loading).color(Composer.SOFT)
            .label(() -> loading ? "" : providerName(provider())).mark(Composer.Mark.PROVIDER, () -> loading ? "" : providerId)
            .options(() -> {
                var result = new ArrayList<Composer.Option>();
                for (var item : AgentModels.array(catalog, "providers")) {
                    var info = item.getAsJsonObject();
                    if (info.has("available") && info.get("available").getAsBoolean())
                        result.add(new Composer.Option(id(info), providerName(info), 0, id(info).equals(AgentModels.text(defaults, "providerId")), id(info).equals(providerId)));
                }
                return result;
            }, value -> { if (!value.equals(providerId)) selectProvider(value); });
        var model = new Composer.Control("M", GLFW.GLFW_KEY_M, "Model").locked(() -> loading)
            .label(() -> loading ? "..." : models.modelLabel())
            .options(() -> models.choices().stream().map(row -> {
                String id = AgentModels.text(row, "model"), label = AgentModels.text(row, "displayName");
                return new Composer.Option(id, label.isBlank() ? id : label, 0, defaultProvider() && id.equals(AgentModels.text(defaults, "model")), id.equals(models.model));
            }).toList(), value -> { models.model = value; models.normalize(); });
        var reasoning = new Composer.Control("R", GLFW.GLFW_KEY_R, "Reasoning").locked(() -> loading).color(Composer.SOFT)
            .shown(() -> !models.efforts().isEmpty()).label(() -> Composer.capitalize(models.effort))
            .options(() -> models.efforts().stream().map(effort -> new Composer.Option(effort, Composer.capitalize(effort), 0,
                defaultProvider() && effort.equals(AgentModels.text(defaults, "reasoningLevel")), effort.equals(models.effort))).toList(), value -> models.effort = value);
        var fast = new Composer.Control("F", GLFW.GLFW_KEY_F, "Fast").label(() -> "Fast").shown(models::hasSpeedChoices)
            .toggle(() -> !models.serviceTier.equals("default"), models::toggleFast);
        var face = new Composer.Control("B", GLFW.GLFW_KEY_B, "Body").locked(() -> loading).mark(Composer.Mark.BODY, () -> body)
            .label(() -> Composer.bodyLabel(body))
            .options(() -> bodies.stream().map(id -> new Composer.Option(id, Composer.bodyLabel(id), 0, false, id.equals(body))).toList(), value -> body = value);
        return new Composer(input, List.of(project, worktree, approvals), List.of(provider, model, reasoning, fast), face,
            () -> name, value -> name = value, () -> behaviors, () -> {}).inline();
    }

    // --- settings

    private List<JsonObject> projects() {
        var rows = new ArrayList<JsonObject>();
        for (var item : AgentModels.array(access.projects(), "projects")) rows.add(item.getAsJsonObject());
        rows.sort(Comparator.comparingInt((JsonObject row) -> switch (AgentModels.text(row, "kind")) { case "world" -> 0; case "personal" -> 2; default -> 1; })
            .thenComparing(row -> AgentModels.text(row, "name"), String.CASE_INSENSITIVE_ORDER));
        return rows;
    }
    private String worldProjectId() { return projects().stream().filter(row -> AgentModels.text(row, "kind").equals("world")).map(SpawnScreen::id).findFirst().orElse(""); }
    private boolean worldProject() { return AgentModels.worldProject(access.projects(), projectId); }
    private static String id(JsonObject row) { return AgentModels.text(row, "id"); }
    private JsonObject project() { return projects().stream().filter(row -> id(row).equals(projectId)).findFirst().orElseGet(JsonObject::new); }
    private String projectName(JsonObject row) { return AgentModels.text(row, "kind").equals("world") ? "This world" : AgentModels.text(row, "name"); }
    private boolean defaultProvider() { return providerId.equals(AgentModels.text(defaults, "providerId")); }

    private JsonObject provider() {
        for (var item : AgentModels.array(catalog, "providers"))
            if (id(item.getAsJsonObject()).equals(providerId)) return item.getAsJsonObject();
        return new JsonObject();
    }

    /** A new project starts over from its own defaults: BB's for the project, as last used from here. */
    private void selectProject(String id) {
        projectId = id;
        worktree = worktreeAvailable = false;
        // World and project agents keep different behaviors; each starts from the player's defaults for its kind.
        if (behaviors == null || behaviors.world != worldProject()) behaviors = Composer.Behaviors.defaults(worldProject());
        int current = ++version;
        loading = true;
        status = "";
        var creation = worldProject() ? CompletableFuture.completedFuture(new JsonObject()) : access.projectCreationOptions(id);
        access.projectExecutionOptions(id).thenCombine(creation, (options, place) -> new JsonObject[]{options, place})
            .whenComplete((both, failure) -> Minecraft.getInstance().execute(() -> {
                if (current != version) return;
                if (failure != null) { loading = false; status = "Could not load this project's defaults: " + AgentModels.error(failure); return; }
                defaults = both[0];
                worktreeAvailable = both[1].has("worktreeAvailable") && both[1].get("worktreeAvailable").getAsBoolean();
                permissionMode = AgentModels.text(defaults, "permissionMode");
                loadProvider(AgentModels.text(defaults, "providerId"), true, current);
            }));
    }

    private void selectProvider(String id) {
        int current = ++version;
        loading = true;
        loadProvider(id, false, current);
    }

    /** The project's model and reasoning apply only to its own provider; another provider starts from its own default. */
    private void loadProvider(String id, boolean useDefaults, int current) {
        access.catalog(id).whenComplete((result, failure) -> Minecraft.getInstance().execute(() -> {
            if (current != version) return;
            if (failure != null) { loading = false; status = "Model list unavailable: " + AgentModels.error(failure); return; }
            catalog = result;
            String available = "";
            for (var item : AgentModels.array(result, "providers")) {
                var info = item.getAsJsonObject();
                if (!info.has("available") || !info.get("available").getAsBoolean()) continue;
                if (available.isBlank() || id(info).equals(id)) available = id(info);
            }
            if (available.isBlank()) { loading = false; status = "No provider is available in BB."; return; }
            if (!available.equals(id)) { loadProvider(available, useDefaults, current); return; }
            providerId = id;
            boolean own = useDefaults && defaultProvider();
            models.model = own ? AgentModels.text(defaults, "model") : "";
            models.effort = own ? AgentModels.text(defaults, "reasoningLevel") : "";
            models.serviceTier = own && !AgentModels.text(defaults, "serviceTier").isBlank() ? AgentModels.text(defaults, "serviceTier") : "default";
            models.load(result);
            var modes = AgentModels.permissionModes(provider());
            if (!modes.contains(permissionMode)) permissionMode = modes.contains(AgentModels.text(defaults, "permissionMode")) ? AgentModels.text(defaults, "permissionMode") : modes.isEmpty() ? "" : modes.getFirst();
            bodies.clear();
            for (var item : AgentModels.array(result, "bodies")) bodies.add(item.getAsString());
            bodies.sort(String::compareTo);
            if (!bodies.isEmpty() && !bodies.contains(body)) body = bodies.getFirst();
            loading = false;
            status = models.available() ? "" : "No models available for this provider.";
        }));
    }

    /** An agent starts with its first message, which is what makes its BB thread; without one, Enter starts typing. */
    private void spawn() {
        if (sending || loading || !models.available() || providerId.isBlank()) return;
        String message = input.getValue().strip();
        if (message.isEmpty()) { composer.startTyping(); return; }
        var request = new JsonObject();
        request.addProperty("name", name);
        request.addProperty("body", body);
        request.addProperty("projectId", projectId);
        request.addProperty("providerId", providerId);
        request.addProperty("model", models.model);
        request.addProperty("reasoningLevel", models.effort);
        request.addProperty("serviceTier", models.serviceTier);
        if (!permissionMode.isBlank()) request.addProperty("permissionMode", permissionMode);
        if (worktreeAvailable && !worldProject()) request.addProperty("worktree", worktree);
        request.addProperty("initialTask", message);
        behaviors.write(request);
        sending = true;
        composer.stopTyping();
        composer.close();
        status = "";
        String chosen = projectId;
        access.spawn(request).whenComplete((id, failure) -> Minecraft.getInstance().execute(() -> {
            sending = false;
            if (failure != null) { status = "Could not spawn " + name + ": " + AgentModels.error(failure); return; }
            TooManyAgentsClientSettings.get().setSpawnProject(chosen);
            if (minecraft != null && minecraft.screen == this) onClose();
        }));
    }

    // --- input

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (sending) return true;
        if (!composer.keyPressed(key, scanCode, modifiers, this::spawn) && key == GLFW.GLFW_KEY_ESCAPE) onClose();
        return true;
    }

    @Override public boolean charTyped(char character, int modifiers) { return !sending && composer.charTyped(character, modifiers); }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (sending) return true;
        if (composer.typing && input.isMouseOver(x, y) && !composer.covers(x, y)) return input.mouseClicked(x, y, button);
        composer.mouseClicked(x, y, button);
        return true;
    }

    @Override public void mouseMoved(double x, double y) { composer.mouseMoved(); }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return composer.typing && input.mouseDragged(x, y, button, dx, dy);
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        composer.mouseScrolled(x, y, vertical);
        return true;
    }

    // --- drawing

    /** The world stays in view; only the strip behind the composer is shaded. */
    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partial) {
        graphics.fillGradient(0, height - 80, width, height, 0x00000000, 0x90000000);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partial) {
        renderBackground(graphics, mouseX, mouseY, partial);
        // The composer grows upward with its message, to a third of the screen.
        input.setHeight(Math.clamp(input.getInnerHeight() + 8, 17, height / 3));
        String line = loading ? "Loading " + projectName(project()) + "'s defaults..." : status;
        composer.render(graphics, MARGIN, width - MARGIN, height, "What should " + name + " do?", sending ? "spawning..." : "spawn",
            !input.getValue().isBlank(), line, !status.isEmpty(), mouseX, mouseY, partial);
        composer.renderPopups(graphics, width - MARGIN, mouseX, mouseY);
    }

    private static String providerName(JsonObject info) { String name = AgentModels.text(info, "displayName"); return name.isBlank() ? id(info) : name; }

    // --- the ghost body at the spot

    private static void renderGhost(RenderLevelStageEvent event) {
        var client = Minecraft.getInstance();
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || client.level == null || client.player == null) return;
        if (!(client.screen instanceof SpawnScreen screen)) {
            // Holding the quick key: outline the block space a body would take.
            var spot = hinted();
            if (spot == null) return;
            Vec3 camera = event.getCamera().getPosition();
            var pose = new PoseStack();
            pose.mulPose(event.getModelViewMatrix());
            var buffers = client.renderBuffers().bufferSource();
            LevelRenderer.renderLineBox(pose, buffers.getBuffer(RenderType.lines()), new AABB(spot).move(-camera.x, -camera.y, -camera.z).deflate(0.02), 1, 1, 1, 0.6F);
            buffers.endBatch(RenderType.lines());
            return;
        }
        var ghost = ghost(screen.body);
        if (ghost == null) return;
        Vec3 at = Vec3.atBottomCenterOf(screen.target), camera = event.getCamera().getPosition();
        // Face the player, as the spawned body will.
        float yaw = (float) Math.toDegrees(Math.atan2(client.player.getZ() - at.z, client.player.getX() - at.x)) - 90;
        ghost.moveTo(at.x, at.y, at.z, yaw, 0);
        if (ghost instanceof LivingEntity living) { living.yBodyRot = living.yBodyRotO = living.yHeadRot = living.yHeadRotO = yaw; }
        var pose = new PoseStack();
        pose.mulPose(event.getModelViewMatrix());
        var buffers = client.renderBuffers().bufferSource();
        int light = LevelRenderer.getLightColor(client.level, screen.target);
        client.getEntityRenderDispatcher().render(ghost, at.x - camera.x, at.y - camera.y, at.z - camera.z, yaw, 1, pose, buffers, light);
        int rgb = ProjectColor.rgb(ProjectColor.of(screen.project()));
        LevelRenderer.renderLineBox(pose, buffers.getBuffer(RenderType.lines()), ghost.getBoundingBox().move(-camera.x, -camera.y, -camera.z).inflate(0.02),
            (rgb >> 16 & 255) / 255F, (rgb >> 8 & 255) / 255F, (rgb & 255) / 255F, 1);
        buffers.endBatch();
    }

    /** One model per body type, never added to the world. */
    private static Entity ghost(String body) {
        var level = Minecraft.getInstance().level;
        var cached = GHOSTS.get(body);
        if (cached != null && cached.level() == level) return cached;
        var id = ResourceLocation.tryParse(body);
        var type = id == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        var entity = type == null ? null : type.create(level);
        if (entity == null) return null;
        GHOSTS.put(body, entity);
        return entity;
    }

    // --- diagnostics

    public static JsonObject diagnostics() {
        var result = new JsonObject();
        if (!(Minecraft.getInstance().screen instanceof SpawnScreen screen)) { result.addProperty("open", false); return result; }
        result.addProperty("open", true);
        result.addProperty("name", screen.name);
        result.addProperty("target", screen.target.toShortString());
        result.addProperty("projectId", screen.projectId);
        result.addProperty("project", screen.projectName(screen.project()));
        result.addProperty("providerId", screen.providerId);
        result.addProperty("model", screen.models.model);
        result.addProperty("reasoningLevel", screen.models.effort);
        result.addProperty("serviceTier", screen.models.serviceTier);
        result.addProperty("permissionMode", screen.permissionMode);
        result.addProperty("worktree", screen.worktree);
        result.addProperty("worktreeAvailable", screen.worktreeAvailable);
        result.addProperty("body", screen.body);
        result.addProperty("text", screen.input == null ? "" : screen.input.getValue());
        if (screen.composer != null) for (var entry : screen.composer.diagnostics().entrySet()) result.add(entry.getKey(), entry.getValue());
        result.add("behaviors", screen.behaviors.states.deepCopy());
        result.addProperty("worldBehavior", screen.behaviors.behavior);
        result.addProperty("worldMode", screen.behaviors.mode);
        result.addProperty("loading", screen.loading);
        result.addProperty("sending", screen.sending);
        result.addProperty("status", screen.status);
        result.add("defaults", screen.defaults.deepCopy());
        return result;
    }
}
