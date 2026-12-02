package dev.anya.crmp.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Player-side choices only: this screen never edits a server or the supplied ZIP. */
public final class PresetScreen extends Screen {
    private final Screen parent;
    private int panelLeft, panelTop, panelWidth;
    private static final int PANEL_HEIGHT = 224;
    public PresetScreen(Screen parent) { super(Component.literal("Music Presets")); this.parent = parent; }

    @Override protected void init() {
        panelWidth = Math.min(320, width - 40);
        panelLeft = (width - panelWidth) / 2;
        panelTop = (height - PANEL_HEIGHT) / 2;
        int buttonWidth = inWorld() ? panelWidth - 24 : Math.min(290, width - 24);
        int x = (width - buttonWidth) / 2;
        int top = inWorld() ? panelTop + 42 : Math.max(42, (height - 156) / 2);
        addChoice("Automatic", "auto", "Use the local Unyielding ZIP when available. Follow configured server revisions.", x, top, buttonWidth);
        addChoice("Unyielding (local ZIP)", "unyielding", "Use your locally supplied playlist; keep this choice if the ZIP is temporarily missing.", x, top + 24, buttonWidth);
        addChoice("Standalone fallback", "standalone", "Use the eight original example tracks. No Pokémon recordings are included.", x, top + 48, buttonWidth);
        addChoice("Custom JSON", "custom", "Use config/crmp/client.json without replacing your edits.", x, top + 72, buttonWidth);
        addChoice("Server preset", "server", "Follow the server, including its original default. Menu music stays local.", x, top + 96, buttonWidth);
        addRenderableWidget(Button.builder(Component.literal("Done"), button -> onClose())
            .bounds(x, top + (inWorld() ? 124 : 126), buttonWidth, 20).build());
    }

    private void addChoice(String name, String mode, String tip, int x, int y, int width) {
        addRenderableWidget(Button.builder(Component.literal(name), button -> ClientRuntime.selectPreset(mode))
            .bounds(x, y, width, 20).tooltip(Tooltip.create(Component.literal(tip))).build());
    }

    private boolean inWorld() { return minecraft != null && minecraft.level != null; }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (!inWorld()) {
            super.renderBackground(graphics, mouseX, mouseY, partialTick);
            return;
        }
        // Keep the live world sharp and unobstructed around this bounded panel.
        // Do not invoke Screen's full-screen blur or dimming for an in-world UI.
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + PANEL_HEIGHT, 0xB0202530);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 1, 0xB08EA7C4);
        graphics.fill(panelLeft, panelTop + PANEL_HEIGHT - 1, panelLeft + panelWidth, panelTop + PANEL_HEIGHT, 0xB08EA7C4);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, inWorld() ? panelTop + 10 : 12, 0xFFFFFF);
        var status = ClientRuntime.diagnostics();
        for (var widget : children()) if (widget instanceof Button button && !button.getMessage().getString().equals("Done"))
            button.active = !Boolean.TRUE.equals(status.get("selectionPending"));
        String line = "Selected: " + status.get("selectedPreset") + "  |  Playing: " + status.get("resolvedPreset");
        graphics.drawCenteredString(font, font.plainSubstrByWidth(line, inWorld() ? panelWidth - 24 : width - 20),
            width / 2, inWorld() ? panelTop + 25 : 27, 0xBFD5FF);
        String detail = String.valueOf(status.get("localPackStatus"));
        if (inWorld()) {
            var lines = font.split(Component.literal(detail), panelWidth - 24);
            for (int i = 0; i < Math.min(2, lines.size()); i++)
                graphics.drawString(font, lines.get(i), panelLeft + 12, panelTop + 194 + i * 10, 0xDDDDDD);
            if (mouseX >= panelLeft + 12 && mouseX < panelLeft + panelWidth - 12
                    && mouseY >= panelTop + 194 && mouseY < panelTop + PANEL_HEIGHT - 4)
                graphics.renderTooltip(font, Component.literal(detail), mouseX, mouseY);
        } else {
            graphics.drawCenteredString(font, font.plainSubstrByWidth(detail, width - 20), width / 2, height - 16, 0xDDDDDD);
        }
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { if (minecraft != null) minecraft.setScreen(parent); }
}
