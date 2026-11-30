package toomanyagents.screens;

import com.mojang.blaze3d.platform.InputConstants;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.phys.Vec3;

/** Development checks: screen state, and input through Minecraft's own handlers. Callers guard the world. */
public final class ScreenDiagnostics {
    private ScreenDiagnostics() {}

    public static JsonObject status() {
        var result = new JsonObject();
        result.addProperty("chromium", Chromium.phase().name());
        result.addProperty("progress", Chromium.progress());
        result.addProperty("browsers", Chromium.browsers());
        result.addProperty("scale", Chromium.scale());
        result.addProperty("volume", toomanyagents.TooManyAgentsClientSettings.get().screenVolume());
        result.addProperty("shareLevel", ScreenShare.level().name().toLowerCase(java.util.Locale.ROOT));
        result.addProperty("input", ScreenInput.state());
        result.addProperty("pid", ProcessHandle.current().pid());
        var helpers = new JsonArray();
        ProcessHandle.current().descendants().forEach(process -> helpers.add(process.pid()));
        result.add("helpers", helpers);
        var mc = Minecraft.getInstance();
        result.addProperty("windowActive", mc.isWindowActive());
        result.addProperty("mouseGrabbed", mc.mouseHandler.isMouseGrabbed());
        if (mc.player != null) {
            var player = new JsonObject();
            player.addProperty("x", mc.player.getX());
            player.addProperty("y", mc.player.getY());
            player.addProperty("z", mc.player.getZ());
            player.addProperty("yaw", mc.player.getYRot());
            player.addProperty("pitch", mc.player.getXRot());
            result.add("player", player);
        }
        // Every screen entity the client has, drawn or not, with the browser its view holds.
        var screens = new JsonArray();
        var records = ScreenViews.records();
        if (mc.level != null) for (var entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof ScreenEntity placed)) continue;
            var record = placed.record();
            // The page as this client knows it: only its own screens have one.
            var known = records.containsKey(placed.getUUID()) ? records.get(placed.getUUID()).screen() : record;
            var screen = new JsonObject();
            screen.addProperty("id", record.id());
            screen.addProperty("name", record.name());
            screen.addProperty("owner", placed.owner() == null ? "" : placed.owner().toString());
            screen.addProperty("owned", ScreenViews.owned(placed));
            screen.addProperty("url", known.url());
            screen.addProperty("openedBy", known.openedBy());
            screen.addProperty("entity", placed.getUUID().toString());
            screen.addProperty("pos", placed.getPos().toShortString());
            screen.addProperty("facing", placed.facing().getName());
            screen.addProperty("up", placed.up().getName());
            screen.addProperty("blocks", placed.width() + "x" + placed.height());
            screen.addProperty("holder", placed.holder());
            screen.addProperty("crack", ScreenMining.stage(placed));
            var view = ScreenViews.views().stream().filter(candidate -> candidate.screen == placed).findFirst().orElse(null);
            screen.addProperty("view", view != null);
            screen.addProperty("browser", view != null && view.browser != null);
            if (view != null) {
                screen.addProperty("pixels", view.pixelWidth + "x" + view.pixelHeight);
                screen.addProperty("frame", view.frameWidth() + "x" + view.frameHeight());
                screen.addProperty("scale", view.browser == null ? 0 : view.browser.scale());
                screen.addProperty("pageWidth", view.pageWidth);
                screen.addProperty("pageHeight", view.pageHeight);
                screen.addProperty("chinPixels", view.chinPixels);
                screen.addProperty("rail", view.rail);
                screen.addProperty("drawingOn", ScreenDrawing.on(view));
                screen.addProperty("colorsOpen", ScreenDrawing.choosing(view));
                screen.addProperty("drawingStrokes", ScreenDrawing.strokes(view));
                screen.add("drawing", ScreenDrawing.json(view));
                screen.addProperty("viewUrl", view.url);
                screen.addProperty("browserUrl", view.browser == null ? "" : view.browser.getURL());
                screen.addProperty("painted", view.painted());
                screen.addProperty("live", view.live());
                screen.addProperty("loading", view.loading);
                screen.addProperty("title", view.title == null ? "" : view.title);
                screen.addProperty("pendingCalls", view.pendingCalls());
                screen.addProperty("back", view.canGoBack);
                screen.addProperty("forward", view.canGoForward);
                screen.addProperty("crashed", view.crashed);
                screen.addProperty("editable", view.editable);
                screen.addProperty("cursor", view.cursor);
                screen.addProperty("muted", ScreenAudio.muted(view));
                var sound = ScreenAudio.sound(view.browser);
                if (sound != null) {
                    var audio = new JsonObject();
                    audio.addProperty("frames", sound.frames.size());
                    audio.addProperty("gain", sound.gain);
                    audio.addProperty("pan", sound.pan);
                    screen.add("audio", audio);
                }
                screen.add("stream", view.owned ? ScreenShare.json(view) : ScreenPicture.json(view));
                screen.add("sound", view.owned ? ScreenShare.soundJson(view) : ScreenHearing.json(view));
                if (!view.owned) screen.add("link", ScreenLink.json(view));
                screen.addProperty("label", view.labelText == null ? "" : view.labelText);
                // Each bar control's local span, world-space centre for aiming real clicks at it, and what it says while pointed at.
                var controls = new JsonObject();
                for (var part : ScreenView.Part.values()) {
                    var center = view.partCenter(part);
                    var control = new JsonObject();
                    control.addProperty("start", view.start(part));
                    control.addProperty("end", view.end(part));
                    control.addProperty("top", view.top(part));
                    control.addProperty("bottom", view.bottom(part));
                    control.addProperty("x", center.x);
                    control.addProperty("y", center.y);
                    control.addProperty("z", center.z);
                    String hint = ScreenBezel.hint(view, part);
                    if (hint != null) control.addProperty("hint", hint);
                    controls.add(part.name().toLowerCase(), control);
                }
                for (int i = 0; i < ScreenDrawing.COLORS.size(); i++) {
                    var b = view.swatch(i);
                    var swatch = area(view, new double[] {b.x(), b.y(), b.width(), b.height()});
                    swatch.addProperty("visible", ScreenDrawing.choosing(view));
                    controls.add("swatch_" + i, swatch);
                }
                for (var action : ScreenView.BlankAction.values()) {
                    var bounds = view.blankBounds(action);
                    var center = view.topLeft.add(view.rightVector.scale(bounds.x() + bounds.width() / 2))
                        .add(view.upVector.scale(-(bounds.y() + bounds.height() / 2)));
                    var control = new JsonObject();
                    control.addProperty("visible", view.url.isBlank());
                    control.addProperty("left", bounds.x());
                    control.addProperty("top", bounds.y());
                    control.addProperty("width", bounds.width());
                    control.addProperty("height", bounds.height());
                    control.addProperty("x", center.x());
                    control.addProperty("y", center.y());
                    control.addProperty("z", center.z());
                    controls.add("blank_" + action.name().toLowerCase(java.util.Locale.ROOT), control);
                }
                // The native file picker's controls and visible rows, where they are whether or not it's shown.
                var picker = view.picker;
                var layout = picker == null ? null : picker.layout();
                for (var control : FilePicker.Control.values()) {
                    var json = layout == null ? new JsonObject() : area(view, picker.blocks(layout.control(control)));
                    json.addProperty("visible", picker != null);
                    json.addProperty("enabled", picker != null && (control != FilePicker.Control.BACK || picker.hasParent()));
                    controls.add("picker_" + control.name().toLowerCase(java.util.Locale.ROOT), json);
                }
                if (picker == null) screen.add("picker", JsonNull.INSTANCE);
                else {
                    var json = new JsonObject();
                    json.addProperty("path", picker.folder);
                    json.addProperty("field", picker.field.toString());
                    json.addProperty("caret", picker.caret);
                    json.addProperty("anchor", picker.anchor);
                    json.addProperty("focus", picker.focus.name().toLowerCase(java.util.Locale.ROOT));
                    json.addProperty("loading", picker.loading);
                    json.addProperty("hidden", picker.hidden);
                    json.addProperty("scroll", picker.scroll);
                    json.addProperty("scrollMax", Math.max(0, picker.shown.size() - layout.rows()));
                    json.addProperty("visibleRows", layout.rows());
                    json.addProperty("total", picker.shown.size());
                    json.addProperty("selected", picker.selected);
                    json.addProperty("selectedName", picker.selected >= 0 && picker.selected < picker.shown.size() ? picker.shown.get(picker.selected).name() : "");
                    json.addProperty("error", picker.error.isEmpty() ? view.fileError : picker.error);
                    json.addProperty("notice", picker.notice);
                    json.addProperty("truncated", picker.truncated);
                    json.addProperty("painted", picker.painted());
                    json.addProperty("action", picker.action == null ? "" : picker.action.name().toLowerCase(java.util.Locale.ROOT));
                    json.addProperty("scale", layout.scale());
                    int hoveredRow = picker.hoveredRow();
                    var rows = new JsonArray();
                    for (int index = picker.scroll; index < picker.shown.size() && index < picker.scroll + layout.rows(); index++) {
                        var entry = picker.shown.get(index);
                        var row = area(view, picker.blocks(picker.rowBox(layout, index)));
                        row.addProperty("index", index);
                        row.addProperty("name", entry.name());
                        row.addProperty("directory", entry.directory());
                        row.addProperty("link", entry.link());
                        row.addProperty("selected", index == picker.selected);
                        row.addProperty("hovered", index == hoveredRow);
                        if (entry.directory()) for (var action : FilePicker.Action.values()) {
                            var button = area(view, picker.blocks(picker.actionBox(layout, index, action)));
                            button.addProperty("visible", picker.showsActions(index, hoveredRow));
                            row.add(action.name().toLowerCase(java.util.Locale.ROOT), button);
                        }
                        rows.add(row);
                    }
                    json.add("rows", rows);
                    screen.add("picker", json);
                }
                screen.addProperty("fileError", view.fileError);
                screen.addProperty("fileGrant", view.access != null && (view.access.root() != null || view.access.remote() != null));
                screen.add("controls", controls);
                var page = view.center();
                screen.addProperty("pageCenter", page.x + "," + page.y + "," + page.z);
            }
            screens.add(screen);
        }
        result.add("screens", screens);
        result.addProperty("views", ScreenViews.views().size());
        var browsers = new JsonArray();
        for (var view : ScreenViews.views()) {
            var browser = new JsonObject();
            browser.addProperty("screen", view.entry.screen().id());
            browser.addProperty("tracked", view.screen != null && !view.screen.isRemoved());
            browser.addProperty("browser", view.browser != null);
            browser.addProperty("picker", view.picker != null);
            browser.addProperty("ready", view.browser != null && view.browser.ready());
            browser.addProperty("builtin", view.browser != null && view.browser.builtin);
            browser.addProperty("browserId", view.browser == null ? -1 : view.browser.getIdentifier());
            browser.addProperty("access", view.access != null);
            browser.addProperty("historyBehind", view.behind.size());
            browser.addProperty("historyAhead", view.ahead.size());
            browser.addProperty("generation", view.generation);
            browser.addProperty("live", view.live());
            browser.addProperty("pendingCalls", view.pendingCalls());
            browser.addProperty("departing", view.departing());
            browser.addProperty("granting", view.granting());
            browser.addProperty("owned", view.owned);
            browsers.add(browser);
        }
        result.add("browserViews", browsers);
        result.add("fileWatches", FileWatches.diagnostics());
        result.addProperty("deniedNavigations", Chromium.deniedNavigations());
        result.addProperty("deniedRequests", Chromium.deniedRequests());
        result.add("placement", ScreenPlacement.state());
        // The server's index, as last published from its own thread.
        var server = mc.getSingleplayerServer();
        var index = server == null ? null : ScreenIndex.snapshot(server);
        if (index != null) result.add("index", index);
        // A guest's own screens, as the host lists them, with the pages kept here.
        if (server == null) {
            var own = new JsonArray();
            for (var entry : GuestScreens.records().values()) {
                var row = entry.json();
                row.addProperty("url", entry.screen().url());
                row.addProperty("openedBy", entry.screen().openedBy());
                row.addProperty("revision", entry.screen().revision());
                row.addProperty("awake", GuestScreens.awake(entry.entity()));
                own.add(row);
            }
            result.addProperty("joinedWorld", GuestScreens.world() == null ? "" : GuestScreens.world());
            result.add("guestScreens", own);
        }
        // Screen items in the player's inventory.
        var items = new JsonArray();
        if (mc.player != null) {
            var inventory = mc.player.getInventory();
            for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
                var stack = inventory.getItem(slot);
                if (!stack.is(Screens.ITEM.get())) continue;
                var item = describe(stack);
                item.addProperty("slot", slot);
                items.add(item);
            }
        }
        result.add("items", items);
        // Screen items lying in the world, e.g. one just popped off a wall. age is client ticks since it appeared.
        var dropped = new JsonArray();
        if (mc.level != null) for (var entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof ItemEntity lying) || !lying.getItem().is(Screens.ITEM.get())) continue;
            var item = describe(lying.getItem());
            item.addProperty("entity", lying.getUUID().toString());
            item.addProperty("x", lying.getX());
            item.addProperty("y", lying.getY());
            item.addProperty("z", lying.getZ());
            item.addProperty("age", lying.getAge());
            dropped.add(item);
        }
        result.add("droppedItems", dropped);
        return result;
    }

    /** A page area, left, top, width and height in blocks, with its world-space centre for aiming real clicks. */
    private static JsonObject area(ScreenView view, double[] box) {
        var center = view.topLeft.add(view.rightVector.scale(box[0] + box[2] / 2)).add(view.upVector.scale(-(box[1] + box[3] / 2)));
        var json = new JsonObject();
        json.addProperty("left", box[0]);
        json.addProperty("top", box[1]);
        json.addProperty("width", box[2]);
        json.addProperty("height", box[3]);
        json.addProperty("x", center.x);
        json.addProperty("y", center.y);
        json.addProperty("z", center.z);
        return json;
    }

    /** A screen item: its count, any data components, and its tooltip as the player sees it. */
    private static JsonObject describe(ItemStack stack) {
        var mc = Minecraft.getInstance();
        var item = new JsonObject();
        item.addProperty("count", stack.getCount());
        item.addProperty("components", stack.getComponentsPatch().isEmpty() ? 0 : stack.getComponentsPatch().size());
        var tooltip = new JsonArray();
        for (var line : stack.getTooltipLines(Item.TooltipContext.of(mc.level), mc.player, TooltipFlag.Default.NORMAL)) tooltip.add(line.getString());
        item.add("tooltip", tooltip);
        return item;
    }

    public static JsonObject develop(String action, JsonObject request) {
        var mc = Minecraft.getInstance();
        long window = mc.getWindow().handle();
        switch (action) {
            case "dev_command" -> {
                var server = mc.getSingleplayerServer();
                var playerId = mc.player.getUUID();
                String command = request.get("command").getAsString();
                long deadline = System.nanoTime() + 2_000_000_000L;
                server.execute(() -> {
                    var player = server.getPlayerList().getPlayer(playerId);
                    if (System.nanoTime() > deadline || !server.isRunning() || player == null) return;
                    //? if >=26.3 {
                    var source = player.createCommandSourceStack().withPermission(net.minecraft.server.permissions.LevelBasedPermissionSet.OWNER);
                    //?} else
                    /*var source = player.createCommandSourceStack().withPermission(4);*/
                    server.getCommands().performPrefixedCommand(source, command);
                });
            }
            case "dev_aim" -> mc.player.lookAt(EntityAnchorArgument.Anchor.EYES,
                new Vec3(request.get("x").getAsDouble(), request.get("y").getAsDouble(), request.get("z").getAsDouble()));
            case "dev_mouse" -> {
                int button = request.has("button") ? request.get("button").getAsInt() : 0;
                int modifiers = request.has("modifiers") ? request.get("modifiers").getAsInt() : 0;
                String phase = request.has("phase") ? request.get("phase").getAsString() : "click";
                //? if >=26.3 {
                // Requests number the buttons as GLFW does: 0 left, 1 right, 2 middle.
                var info = new net.minecraft.client.input.MouseButtonInfo(switch (button) {
                    case 0 -> InputConstants.MOUSE_BUTTON_LEFT;
                    case 1 -> InputConstants.MOUSE_BUTTON_RIGHT;
                    case 2 -> InputConstants.MOUSE_BUTTON_MIDDLE;
                    default -> button;
                }, modifiers);
                if (!phase.equals("release")) mc.mouseHandler.onButton(window, info, InputConstants.PRESS);
                if (!phase.equals("press")) mc.mouseHandler.onButton(window, info, InputConstants.RELEASE);
                //?} else {
                /*if (!phase.equals("release")) mc.mouseHandler.onPress(window, button, InputConstants.PRESS, modifiers);
                if (!phase.equals("press")) mc.mouseHandler.onPress(window, button, InputConstants.RELEASE, modifiers);
                *///?}
            }
            case "dev_mouse_move" -> {
                double dx = request.get("x").getAsDouble(), dy = request.get("y").getAsDouble();
                if (!Double.isFinite(dx) || !Double.isFinite(dy) || Math.abs(dx) > 10000 || Math.abs(dy) > 10000)
                    throw new IllegalArgumentException("Mouse deltas must be finite and at most 10000");
                //? if >=26.3 {
                mc.mouseHandler.onMove(window, mc.mouseHandler.xpos(), mc.mouseHandler.ypos(), 0, 0);
                mc.mouseHandler.onMove(window, mc.mouseHandler.xpos() + dx, mc.mouseHandler.ypos() + dy, dx, dy);
                //?} else {
                /*mc.mouseHandler.onMove(window, mc.mouseHandler.xpos(), mc.mouseHandler.ypos());
                mc.mouseHandler.onMove(window, mc.mouseHandler.xpos() + dx, mc.mouseHandler.ypos() + dy);
                *///?}
                mc.mouseHandler.handleAccumulatedMovement();
            }
            case "dev_scroll" -> mc.mouseHandler.onScroll(window, 0, request.get("y").getAsDouble());
            //? if >=26.3 {
            case "dev_char" -> request.get("text").getAsString().codePoints().forEach(c -> mc.keyboardHandler.charTyped(window, new net.minecraft.client.input.CharacterEvent(c)));
            //?} else
            /*case "dev_char" -> request.get("text").getAsString().codePoints().forEach(c -> mc.keyboardHandler.charTyped(window, c, 0));*/
            default -> throw new IllegalArgumentException("Unknown screen check " + action);
        }
        return status();
    }
}
