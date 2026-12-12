package toomanyagents.ui;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.FittingMultiLineTextWidget;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.layouts.FrameLayout;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.layouts.SpacerElement;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import toomanyagents.BbSetup;
import toomanyagents.update.Updates;

/** The mod's own update, on vanilla's menu background: accept the update, follow its progress, then quit to restart. */
public final class UpdateScreen extends Screen {
    private static final int SPACING = 8;
    private static final int BUTTON_ROW = 20 + SPACING;

    private final Screen back;
    private Updates.View view;
    private boolean required;
    private LinearLayout layout;
    private MultiLineTextWidget status;
    private SpacerElement bar;
    private Component narration;

    public UpdateScreen(Screen back) {
        super(Component.literal("Too Many Agents update"));
        this.back = back;
    }

    @Override protected void init() {
        view = Updates.view();
        required = Updates.required();
        var phase = view.phase();
        int w = Math.min(width - 32, 300);
        boolean release = phase == Updates.Phase.AVAILABLE;

        var heading = text(Component.literal(heading()).withStyle(ChatFormatting.BOLD), w);
        status = text(statusText(), w);
        bar = phase == Updates.Phase.DOWNLOADING ? new SpacerElement(Math.min(w, 200), 10) : null;
        String notes = release && view.notes() != null ? view.notes().strip() : "";
        var when = release ? text(Component.literal("You’ll need to restart Minecraft."), w) : null;

        layout = LinearLayout.vertical().spacing(SPACING);
        layout.defaultCellSetting().alignHorizontallyCenter();
        layout.addChild(heading);
        layout.addChild(status);
        if (bar != null) layout.addChild(bar);
        if (!notes.isEmpty()) {
            // The rest of the screen, so long notes scroll in a box instead of pushing the buttons off.
            int used = heading.getHeight() + status.getHeight() + when.getHeight() + (width < 320 ? 2 : 1) * BUTTON_ROW + 4 * SPACING;
            int room = height - 40 - used;
            var text = Component.literal(notes);
            var plain = text(text, w);
            if (plain.getHeight() <= room) layout.addChild(plain);
            // The scroll bar hangs off the box's right edge, so the box moves over to keep the pair centered.
            else layout.addChild(new FittingMultiLineTextWidget(0, 0, w - 8, Math.max(36, room), text, font), s -> s.paddingRight(8));
        }
        if (when != null) layout.addChild(when);

        if (phase != Updates.Phase.DOWNLOADING) {
            var buttons = layout.addChild(buttonRow(width), s -> s.paddingTop(SPACING));
            switch (phase) {
                case AVAILABLE -> {
                    buttons.addChild(button("Update now", Updates::download));
                    buttons.addChild(button("Ignore", this::onClose));
                }
                case FAILED -> {
                    buttons.addChild(button("Try again", Updates::retry));
                    buttons.addChild(button("Continue without updating", this::onClose));
                }
                case CHECKING, BLOCKED -> buttons.addChild(button("Back", this::onClose));
                case READY -> buttons.addChild(button("Quit Minecraft", minecraft::stop));
                case CURRENT -> buttons.addChild(button("Done", this::onClose));
            }
        }

        narration = release ? CommonComponents.joinForNarration(heading.getMessage(), status.getMessage(),
            Component.literal(notes), when.getMessage()) : CommonComponents.joinForNarration(heading.getMessage(), status.getMessage());
        layout.visitWidgets(this::addRenderableWidget);
        arrange();
    }

    private void arrange() {
        layout.arrangeElements();
        FrameLayout.centerInRectangle(layout, getRectangle());
    }

    /** Follows the update as it moves along: a new phase rebuilds the screen, progress only changes its line. */
    @Override public void tick() {
        var next = Updates.view();
        if (next == view && required == Updates.required()) return;
        if (next.phase() != view.phase() || required != Updates.required() || next.phase() != Updates.Phase.DOWNLOADING) {
            rebuildWidgets();
            triggerImmediateNarration(false);
            return;
        }
        view = next;
        var line = statusText();
        if (!line.getString().equals(status.getMessage().getString())) {
            status.setMessage(line);
            narration = CommonComponents.joinForNarration(Component.literal(heading()), line);
            arrange();
        }
    }

    private String heading() {
        String name = view.version() == null || view.version().isBlank() ? "Too Many Agents" : "Too Many Agents " + view.version();
        return switch (view.phase()) {
            case CHECKING -> "Too Many Agents updates";
            case CURRENT -> "Too Many Agents is up to date";
            case AVAILABLE -> name + (required ? " is needed" : " is available");
            case DOWNLOADING -> "Updating Too Many Agents";
            case READY -> name + " is ready";
            case FAILED -> "Too Many Agents couldn't update";
            case BLOCKED -> "Too Many Agents update unavailable";
        };
    }

    private Component statusText() {
        String yours = "You have " + BbSetup.version() + ".";
        String line = switch (view.phase()) {
            case CHECKING -> or(view.message(), "Checking for a new version.");
            case CURRENT -> "You have " + BbSetup.version() + ", the latest version.";
            case AVAILABLE -> (required ? "Another installation updated. Update this one to use agents and screens. " : "")
                + yours + (blank(view.size()) ? "" : " Download size " + view.size() + ".");
            case DOWNLOADING -> or(view.message(), "Preparing the update…");
            case READY -> "Quit Minecraft, then reopen it from your launcher to finish the update.";
            case FAILED, BLOCKED -> or(view.message(), "The update couldn't be checked.");
        };
        var text = Component.literal(line);
        return view.phase() == Updates.Phase.FAILED ? text : text.withStyle(ChatFormatting.GRAY);
    }

    private MultiLineTextWidget text(Component text, int width) {
        return new MultiLineTextWidget(text, font).setMaxWidth(width).setCentered(true);
    }

    static LinearLayout buttonRow(int width) {
        return (width < 320 ? LinearLayout.vertical() : LinearLayout.horizontal()).spacing(SPACING);
    }

    private static Button button(String label, Runnable action) {
        return Button.builder(Component.literal(label), button -> action.run()).build();
    }

    private static boolean blank(String text) { return text == null || text.isBlank(); }

    private static String or(String text, String fallback) { return blank(text) ? fallback : text; }

    @Override public Component getNarrationMessage() { return narration == null ? title : narration; }

    @Override public boolean shouldCloseOnEsc() {
        return switch (Updates.view().phase()) {
            case DOWNLOADING, READY -> false;
            default -> true;
        };
    }

    @Override public void onClose() {
        if (!shouldCloseOnEsc()) return;
        minecraft.gui.setScreen(back);
    }

    @Override public void extractBackground(GuiGraphicsExtractor g/*? if <26.4 {*//*, int mouseX, int mouseY, float delta*//*?}*/) {
        super.extractBackground(g/*? if <26.4 {*//*, mouseX, mouseY, delta*//*?}*/);
        if (bar != null) drawProgress(g, bar, view.percent());
    }

    /** Like the loading screen's bar, with a travelling block while the size is unknown. */
    static void drawProgress(GuiGraphicsExtractor g, SpacerElement bar, int percent) {
        int x = bar.getX(), y = bar.getY(), w = bar.getWidth(), h = bar.getHeight();
        g.outline(x, y, w, h, 0xFFA0A0A0);
        int length = w - 4;
        int from = 0, to = length * Math.min(percent, 100) / 100;
        if (percent < 0) {
            int span = length / 5, range = length - span;
            from = Math.abs((int) Math.floorMod(System.currentTimeMillis() / 6, range * 2L) - range);
            to = from + span;
        }
        if (to > from) g.fill(x + 2 + from, y + 2, x + 2 + to, y + h - 2, 0xFFFFFFFF);
    }
}
