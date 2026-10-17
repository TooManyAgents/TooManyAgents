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
 * The quick key (` by default) + right-click a block: a new agent stands there. The message box sits where
 * vanilla's chat box does, with the agent's settings in a row beneath it. Each setting has a letter that opens its list, and 1-9 picks from the list.
 * The chat key starts typing; Esc steps back out of a list, out of typing, then out of the screen.
 * Settings start from the project's BB defaults and switch with the project.
 */
public final class SpawnScreen extends Screen {
    private static final int WHITE = 0xFFFFFFFF, MUTED = 0xFF9A9A9A, DIM = 0xFF6E6E6E, LIT = 0xFFFFDE7A, ERROR = 0xFFFF9A9A;
    private static final int PANEL = 0xC0000000, EDGE = 0x30FFFFFF, HOVER = 0x28FFFFFF, ROW = 12, MARGIN = 4;
    private static final AgentPortraits PORTRAITS = new AgentPortraits();
    private static final Map<String, Entity> GHOSTS = new HashMap<>();

    private enum Setting {
        PROJECT(GLFW.GLFW_KEY_P, "P"), WORKTREE(GLFW.GLFW_KEY_W, "W"), APPROVALS(GLFW.GLFW_KEY_A, "A"),
        PROVIDER(GLFW.GLFW_KEY_H, "H"), MODEL(GLFW.GLFW_KEY_M, "M"), REASONING(GLFW.GLFW_KEY_R, "R"), FAST(GLFW.GLFW_KEY_F, "F"),
        BODY(GLFW.GLFW_KEY_B, "B");
        final int key; final String letter;
        Setting(int key, String letter) { this.key = key; this.letter = letter; }
        boolean toggle() { return this == WORKTREE || this == FAST; }
    }
    private record Option(String value, String label, int color, boolean isDefault, boolean current) {}
    private record Hit(int x0, int y0, int x1, int y1, Runnable action, Setting setting) {
        boolean contains(double x, double y) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    }

    private final AgentUiAccess access;
    private final BlockPos target;
    private final String name;
    private String body = StarterAgents.body(), projectId, providerId = "", permissionMode = "";
    private boolean worktree, worktreeAvailable;
    private final AgentModels models = new AgentModels();
    private JsonObject catalog = new JsonObject(), defaults = new JsonObject();
    private final List<String> bodies = new ArrayList<>();
    private int version;
    private boolean loading, sending, typing, skipChar, mouseMoved;
    private String status = "";
    private Setting open;
    private int highlight, scroll;
    /** Typed letters narrowing a long list. */
    private String filter = "";
    private ChatInput input;
    private final List<Hit> hits = new ArrayList<>();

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
        // The input wraps at the width it is made with, so it is remade when the screen resizes.
        input = new ChatInput(font, MARGIN + 19, 0, width - MARGIN - 19 - sendWidth("spawning...") - 12).bare();
        input.setValue(text);
        input.setFocused(typing);
    }

    // --- settings

    private List<JsonObject> projects() {
        var rows = new ArrayList<JsonObject>();
        for (var item : AgentModels.array(access.projects(), "projects")) rows.add(item.getAsJsonObject());
        rows.sort(Comparator.comparingInt((JsonObject row) -> switch (AgentModels.text(row, "kind")) { case "world" -> 0; case "personal" -> 2; default -> 1; })
            .thenComparing(row -> AgentModels.text(row, "name"), String.CASE_INSENSITIVE_ORDER));
        return rows;
    }
    private String worldProjectId() { return AgentModels.text(AgentModels.object(access.projects(), "world"), "worldProjectId"); }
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
        open = null;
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

    private boolean shown(Setting setting) {
        return switch (setting) {
            case WORKTREE -> worktreeAvailable && !worldProject();
            case FAST -> models.hasSpeedChoices();
            default -> true;
        };
    }

    private boolean on(Setting setting) { return setting == Setting.WORKTREE ? worktree : !models.serviceTier.equals("default"); }

    private List<Option> options(Setting setting) {
        var result = new ArrayList<Option>();
        switch (setting) {
            case PROJECT -> { for (var row : projects()) result.add(new Option(id(row), projectName(row), 0xFF000000 | ProjectColor.rgb(ProjectColor.of(row)), false, id(row).equals(projectId))); }
            case PROVIDER -> {
                for (var item : AgentModels.array(catalog, "providers")) {
                    var info = item.getAsJsonObject();
                    if (info.has("available") && info.get("available").getAsBoolean())
                        result.add(new Option(id(info), providerName(info), 0, id(info).equals(AgentModels.text(defaults, "providerId")), id(info).equals(providerId)));
                }
            }
            case MODEL -> {
                for (var model : models.choices()) {
                    String id = AgentModels.text(model, "model"), label = AgentModels.text(model, "displayName");
                    result.add(new Option(id, label.isBlank() ? id : label, 0, defaultProvider() && id.equals(AgentModels.text(defaults, "model")), id.equals(models.model)));
                }
            }
            case REASONING -> { for (var effort : models.efforts()) result.add(new Option(effort, capitalize(effort), 0, defaultProvider() && effort.equals(AgentModels.text(defaults, "reasoningLevel")), effort.equals(models.effort))); }
            case APPROVALS -> { for (var mode : AgentModels.permissionModes(provider())) result.add(new Option(mode, AgentModels.permissionLabel(mode), 0, mode.equals(AgentModels.text(defaults, "permissionMode")), mode.equals(permissionMode))); }
            case BODY -> { for (var id : bodies) result.add(new Option(id, bodyLabel(id), 0, false, id.equals(body))); }
            default -> {}
        }
        return result;
    }

    /** Lists longer than the number keys reach take typed letters as a filter instead of setting keys. */
    private boolean searchable(Setting setting) { return options(setting).size() > 9; }

    /** The open list's rows that match the filter. */
    private List<Option> visible() {
        String needle = filter.toLowerCase(java.util.Locale.ROOT);
        return options(open).stream().filter(option -> option.label().toLowerCase(java.util.Locale.ROOT).contains(needle)).toList();
    }

    private void choose(Setting setting, String value) {
        switch (setting) {
            case PROJECT -> { if (!value.equals(projectId)) selectProject(value); }
            case PROVIDER -> { if (!value.equals(providerId)) selectProvider(value); }
            case MODEL -> { models.model = value; models.normalize(); }
            case REASONING -> models.effort = value;
            case APPROVALS -> permissionMode = value;
            case BODY -> body = value;
            default -> {}
        }
    }

    /** A letter opens its list, or flips a switch. The same letter again closes the list. */
    private void press(Setting setting) {
        if (!shown(setting) || loading && setting != Setting.PROJECT) return;
        if (setting == Setting.WORKTREE) { worktree = !worktree; open = null; return; }
        if (setting == Setting.FAST) {
            var fast = models.serviceTiers().stream().map(tier -> AgentModels.text(tier, "id")).filter(id -> !id.equals("default")).findFirst().orElse("default");
            models.serviceTier = on(Setting.FAST) ? "default" : fast;
            open = null;
            return;
        }
        if (open == setting) { open = null; return; }
        open = setting;
        filter = "";
        mouseMoved = false;
        var options = options(setting);
        highlight = Math.max(0, options.stream().map(Option::current).toList().indexOf(true));
        scroll = Math.max(0, highlight - visibleRows(setting) + 1);
    }

    private void pick(int index) {
        var options = visible();
        if (index < 0 || index >= options.size()) return;
        var setting = open;
        open = null;
        choose(setting, options.get(index).value());
    }

    /** Scrolling over a setting steps through it without opening the list. */
    private void step(Setting setting, int direction) {
        if (setting.toggle()) { press(setting); return; }
        if (loading) return;
        var options = options(setting);
        if (options.isEmpty()) return;
        int at = Math.max(0, options.stream().map(Option::current).toList().indexOf(true));
        choose(setting, options.get(Math.floorMod(at + direction, options.size())).value());
    }

    private void spawn() {
        if (sending || loading || !models.available() || providerId.isBlank()) return;
        var request = new JsonObject();
        request.addProperty("name", name);
        request.addProperty("body", body);
        request.addProperty("projectId", projectId);
        request.addProperty("providerId", providerId);
        request.addProperty("model", models.model);
        request.addProperty("reasoningLevel", models.effort);
        request.addProperty("serviceTier", models.serviceTier);
        if (!permissionMode.isBlank()) request.addProperty("permissionMode", permissionMode);
        if (shown(Setting.WORKTREE)) request.addProperty("worktree", worktree);
        String message = input.getValue().strip();
        if (!message.isEmpty()) request.addProperty("initialTask", message);
        sending = true;
        typing = false;
        input.setFocused(false);
        open = null;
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
        var before = open;
        boolean wasTyping = typing;
        skipChar = false;
        command(key, scanCode, modifiers);
        // A key that acted as a command never types its letter, except into the filter of a list that stays open.
        if (!wasTyping && !(open != null && open == before && searchable(open))) skipChar = true;
        return true;
    }

    private void command(int key, int scanCode, int modifiers) {
        if (sending) return;
        if (open != null) {
            int count = visible().size();
            boolean search = searchable(open);
            if (search && key == GLFW.GLFW_KEY_BACKSPACE && !filter.isEmpty()) refilter(filter.substring(0, filter.length() - 1));
            else if (search && key == GLFW.GLFW_KEY_ESCAPE && !filter.isEmpty()) refilter("");
            else if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9) pick(scroll + key - GLFW.GLFW_KEY_1);
            else if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
                if (count > 0) highlight = Math.floorMod(highlight + (key == GLFW.GLFW_KEY_DOWN ? 1 : -1), count);
                scroll = Math.clamp(scroll, Math.max(0, highlight - visibleRows(open) + 1), highlight);
            }
            else if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) pick(highlight);
            else if (key == GLFW.GLFW_KEY_ESCAPE) open = null;
            else if (!search && Minecraft.getInstance().options.keyChat.matches(key, scanCode)) { open = null; startTyping(); }
            else if (!search) setting(key).ifPresent(this::press);
            return;
        }
        if (typing) {
            if (key == GLFW.GLFW_KEY_ESCAPE) { typing = false; input.setFocused(false); }
            else if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && (modifiers & GLFW.GLFW_MOD_SHIFT) != 0) input.insertText("\n");
            else if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) spawn();
            else input.keyPressed(key, scanCode, modifiers);
            return;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) onClose();
        else if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) spawn();
        else if (Minecraft.getInstance().options.keyChat.matches(key, scanCode)) startTyping();
        else setting(key).ifPresent(this::press);
    }

    private void startTyping() {
        typing = true;
        input.setFocused(true);
    }

    private java.util.Optional<Setting> setting(int key) {
        for (var setting : Setting.values()) if (setting.key == key) return java.util.Optional.of(setting);
        return java.util.Optional.empty();
    }

    @Override public boolean charTyped(char character, int modifiers) {
        if (skipChar) { skipChar = false; return true; }
        if (open != null && searchable(open) && (Character.isLetter(character) || character == ' ' || character == '-')) {
            refilter(filter + character);
            return true;
        }
        return typing && !sending && input.charTyped(character, modifiers);
    }

    private void refilter(String text) {
        filter = text;
        highlight = scroll = 0;
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (sending || button != 0) return true;
        if (typing && input.isMouseOver(x, y)) return input.mouseClicked(x, y, button);
        for (int i = hits.size() - 1; i >= 0; i--) {
            var hit = hits.get(i);
            if (hit.contains(x, y)) { hit.action().run(); return true; }
        }
        open = null;
        return true;
    }

    @Override public void mouseMoved(double x, double y) { mouseMoved = true; }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        return typing && input.mouseDragged(x, y, button, dx, dy);
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        int direction = vertical > 0 ? -1 : 1;
        if (open != null) {
            int count = visible().size();
            scroll = Math.clamp(scroll + direction, 0, Math.max(0, count - visibleRows(open)));
            return true;
        }
        for (var hit : hits) if (hit.setting() != null && hit.contains(x, y)) { step(hit.setting(), direction); return true; }
        return true;
    }

    // --- drawing

    /** The world stays in view; only the strip behind the composer is shaded. */
    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partial) {
        graphics.fillGradient(0, height - 64, width, height, 0x00000000, 0x90000000);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partial) {
        renderBackground(graphics, mouseX, mouseY, partial);
        hits.clear();
        // The composer grows upward with its message, to a third of the screen.
        input.setHeight(Math.clamp(input.getInnerHeight() + 8, 17, height / 3));
        int chipsY = height - ROW - 2, barY1 = chipsY - 3, barY0 = barY1 - input.getHeight() - 3, x0 = MARGIN, x1 = width - MARGIN;

        // The composer: body, message, and how to spawn.
        panel(graphics, x0, barY0, x1, barY1, typing ? 0x90FFFFFF : EDGE);
        boolean faceHover = within(mouseX, mouseY, x0 + 2, barY0 + 2, x0 + 18, barY0 + 18);
        if (faceHover || open == Setting.BODY) graphics.fill(x0 + 2, barY0 + 2, x0 + 18, barY0 + 18, HOVER);
        PORTRAITS.render(graphics, body, x0 + 3, barY0 + 3, 14);
        hits.add(new Hit(x0 + 2, barY0 + 2, x0 + 18, barY0 + 18, () -> press(Setting.BODY), Setting.BODY));
        if (!typing) badge(graphics, Setting.BODY.letter, x0 + 13, barY0 - 4);
        String send = sending ? "spawning..." : "spawn";
        int sendWidth = sendWidth(send), textX = x0 + 23;
        input.setY(barY0 + 2);
        if (input.getValue().isEmpty()) {
            int x = textX;
            if (!typing) { x += badge(graphics, chatKey(), x, barY0 + 5) + 4; }
            graphics.drawString(font, "What should " + name + " do?", x, barY0 + 6, DIM, false);
        }
        if (typing || !input.getValue().isEmpty()) input.render(graphics, mouseX, mouseY, partial);
        hits.add(new Hit(textX - 2, barY0, x1 - sendWidth - 8, barY1, () -> { open = null; typing = true; input.setFocused(true); }, null));
        int sendX = x1 - 6 - sendWidth;
        badge(graphics, "Enter", sendX, barY1 - 15);
        graphics.drawString(font, send, sendX + badgeWidth("Enter") + 3, barY1 - 14, MUTED, false);
        hits.add(new Hit(sendX - 2, barY0, x1, barY1, this::spawn, null));

        // Settings, under the composer: where it works on the left, how it thinks on the right.
        int x = x0 + 2;
        for (var setting : List.of(Setting.PROJECT, Setting.WORKTREE, Setting.APPROVALS)) if (shown(setting)) x = chip(graphics, setting, x, chipsY, mouseX, mouseY) + 6;
        int right = x1 - 2;
        var rightSide = new ArrayList<Setting>();
        for (var setting : List.of(Setting.PROVIDER, Setting.MODEL, Setting.REASONING, Setting.FAST)) if (shown(setting)) rightSide.add(setting);
        int widths = rightSide.stream().mapToInt(this::chipWidth).sum() + 6 * Math.max(0, rightSide.size() - 1);
        x = Math.max(x + 12, right - widths);
        for (var setting : rightSide) x = chip(graphics, setting, x, chipsY, mouseX, mouseY) + 6;

        String line = loading ? "Loading " + projectName(project()) + "'s defaults..." : status;
        if (!line.isEmpty()) graphics.drawString(font, font.plainSubstrByWidth(line, x1 - x0 - 4), x0 + 2, barY0 - 11, status.isEmpty() ? MUTED : ERROR, true);

        if (open != null) list(graphics, open, barY0, mouseX, mouseY);
    }

    private int sendWidth(String send) { return badgeWidth("Enter") + 3 + font.width(send); }

    private int chipWidth(Setting setting) {
        int label = providerIcon(setting) ? ProviderIcon.SIZE : font.width(chipLabel(setting));
        return (typing ? 0 : badgeWidth(setting.letter) + 4) + (setting == Setting.PROJECT ? 9 : setting.toggle() ? 7 : 0) + label;
    }

    /** The harness chip is just its mark when it has one; the list spells it out. */
    private boolean providerIcon(Setting setting) {
        return setting == Setting.PROVIDER && !loading && ProviderIcon.textureFor(providerId) != null;
    }

    private String chipLabel(Setting setting) {
        if (loading && setting != Setting.PROJECT) return switch (setting) { case MODEL -> "..."; default -> ""; };
        return switch (setting) {
            case PROJECT -> projectName(project());
            case WORKTREE -> "Worktree";
            case APPROVALS -> permissionMode.isBlank() ? "Approvals" : AgentModels.permissionLabel(permissionMode);
            case PROVIDER -> providerName(provider());
            case MODEL -> models.modelLabel();
            case REASONING -> capitalize(models.effort);
            case FAST -> "Fast";
            case BODY -> bodyLabel(body);
        };
    }

    private int chip(GuiGraphics graphics, Setting setting, int x, int y, int mouseX, int mouseY) {
        int width = chipWidth(setting), x1 = x + width;
        if (width == 0 || chipLabel(setting).isEmpty() && setting != Setting.PROJECT) return x - 6;
        if (open == setting || within(mouseX, mouseY, x - 3, y - 2, x1 + 3, y + ROW)) graphics.fill(x - 3, y - 2, x1 + 3, y + ROW, 0x70000000);
        hits.add(new Hit(x - 3, y - 2, x1 + 3, y + ROW, () -> press(setting), setting));
        int at = x;
        if (!typing) at += badge(graphics, setting.letter, at, y) + 4;
        int color = WHITE;
        if (setting == Setting.PROJECT) {
            graphics.fill(at, y + 2, at + 6, y + 8, 0xFF000000 | ProjectColor.rgb(ProjectColor.of(project())));
            at += 9;
        } else if (setting.toggle()) {
            color = on(setting) ? LIT : MUTED;
            graphics.fill(at, y + 3, at + 4, y + 7, color);
            at += 7;
        } else if (setting == Setting.REASONING || setting == Setting.PROVIDER) color = 0xFFD0D0D0;
        if (providerIcon(setting)) ProviderIcon.render(graphics, providerId, at, y + 1);
        else graphics.drawString(font, chipLabel(setting), at, y + 1, color, true);
        return x1;
    }

    private int visibleRows(Setting setting) {
        int top = setting == Setting.PROJECT ? 24 : 20, bottom = setting == Setting.PROJECT ? height - 60 : height - ROW - 30;
        if (setting != Setting.PROJECT && searchable(setting)) bottom -= ROW;
        return Math.max(3, (bottom - top - 8) / ROW);
    }

    private void list(GuiGraphics graphics, Setting setting, int barY0, int mouseX, int mouseY) {
        var all = options(setting);
        if (all.isEmpty()) return;
        var options = visible();
        boolean header = setting == Setting.PROJECT || searchable(setting);
        int rows = Math.max(1, Math.min(options.size(), visibleRows(setting)));
        int labelWidth = font.width("No matches");
        for (var option : all) labelWidth = Math.max(labelWidth, font.width(option.label()));
        boolean icons = setting == Setting.BODY || setting == Setting.PROJECT || setting == Setting.PROVIDER;
        int width = 10 + badgeWidth("9") + 5 + (icons ? 13 : 0) + labelWidth + 10 + font.width("default") + 6 + font.width("✔") + 8;
        int height = rows * ROW + 6 + (header ? ROW : 0);
        int x0, y0;
        if (setting == Setting.PROJECT) { x0 = (this.width - width) / 2; y0 = 24; }
        else {
            var anchor = hits.stream().filter(hit -> hit.setting() == setting).findFirst();
            int left = setting == Setting.BODY ? MARGIN : anchor.map(Hit::x0).orElse(MARGIN);
            x0 = Math.clamp(left, MARGIN, this.width - MARGIN - width);
            y0 = barY0 - 4 - height;
        }
        int x1 = x0 + width, y1 = y0 + height;
        hits.add(new Hit(x0, y0, x1, y1, () -> {}, null));
        panel(graphics, x0, y0, x1, y1, EDGE);
        int y = y0 + 3;
        if (header) {
            String title = capitalize(setting.name().toLowerCase(java.util.Locale.ROOT));
            graphics.drawString(font, title, x0 + 6, y + 2, MUTED, false);
            int at = x0 + 6 + font.width(title) + 8;
            if (filter.isEmpty()) graphics.drawString(font, "type to filter", at, y + 2, DIM, false);
            else graphics.drawString(font, filter + "_", at, y + 2, WHITE, false);
            y += ROW;
        }
        if (options.isEmpty()) graphics.drawString(font, "No matches", x0 + 6 + badgeWidth("9") + 5, y + 2, DIM, false);
        for (int i = 0; i < rows; i++) {
            int index = scroll + i;
            if (index >= options.size()) break;
            var option = options.get(index);
            int rowY = y + i * ROW;
            // The mouse takes the highlight only when it moves, so a resting cursor doesn't fight the arrow keys.
            if (mouseMoved && within(mouseX, mouseY, x0 + 2, rowY, x1 - 2, rowY + ROW)) highlight = index;
            if (index == highlight) graphics.fill(x0 + 2, rowY, x1 - 2, rowY + ROW, HOVER);
            hits.add(new Hit(x0 + 2, rowY, x1 - 2, rowY + ROW, () -> pick(index), null));
            int at = x0 + 6;
            if (i < 9) badge(graphics, String.valueOf(i + 1), at, rowY + 1);
            at += badgeWidth("9") + 5;
            if (setting == Setting.BODY) { PORTRAITS.render(graphics, option.value(), at, rowY + 1, 10); at += 13; }
            else if (setting == Setting.PROJECT) { graphics.fill(at + 2, rowY + 3, at + 8, rowY + 9, option.color()); at += 13; }
            else if (setting == Setting.PROVIDER) { ProviderIcon.render(graphics, option.value(), at, rowY + 2); at += 13; }
            graphics.drawString(font, option.label(), at, rowY + 2, WHITE, false);
            int end = x1 - 6;
            if (option.current()) graphics.drawString(font, "✔", end - font.width("✔"), rowY + 2, WHITE, false);
            if (option.isDefault()) graphics.drawString(font, "default", end - font.width("✔") - 6 - font.width("default"), rowY + 2, DIM, false);
        }
        if (options.size() > rows) {
            // A thin bar shows where the visible rows sit in a longer list.
            int track = rows * ROW, thumb = Math.max(6, track * rows / options.size()), top = y + (track - thumb) * scroll / Math.max(1, options.size() - rows);
            graphics.fill(x1 - 3, top, x1 - 2, top + thumb, 0x80FFFFFF);
        }
    }

    private void panel(GuiGraphics graphics, int x0, int y0, int x1, int y1, int edge) {
        graphics.fill(x0, y0, x1, y1, PANEL);
        graphics.renderOutline(x0, y0, x1 - x0, y1 - y0, edge);
    }

    private int badgeWidth(String label) { return font.width(label) + 4; }

    /** A small key cap, like the quick card's hints. */
    private int badge(GuiGraphics graphics, String label, int x, int y) {
        int width = badgeWidth(label);
        graphics.fill(x, y, x + width, y + 10, 0xFF3A3A3A);
        graphics.fill(x, y + 9, x + width, y + 10, 0xFF1A1A1A);
        graphics.drawString(font, label, x + 2, y + 1, WHITE, false);
        return width;
    }

    private static boolean within(int x, int y, int x0, int y0, int x1, int y1) { return x >= x0 && x < x1 && y >= y0 && y < y1; }
    private static String chatKey() { return Minecraft.getInstance().options.keyChat.getTranslatedKeyMessage().getString(); }
    private static String capitalize(String text) { return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1); }
    private static String bodyLabel(String id) { return capitalize((id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id).replace('_', ' ')); }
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
        result.addProperty("typing", screen.typing);
        result.addProperty("text", screen.input == null ? "" : screen.input.getValue());
        result.addProperty("list", screen.open == null ? "" : screen.open.name().toLowerCase());
        result.addProperty("highlight", screen.highlight);
        result.addProperty("loading", screen.loading);
        result.addProperty("sending", screen.sending);
        result.addProperty("status", screen.status);
        result.add("defaults", screen.defaults.deepCopy());
        return result;
    }
}
