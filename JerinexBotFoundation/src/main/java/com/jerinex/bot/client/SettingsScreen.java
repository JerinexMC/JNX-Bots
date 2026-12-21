package com.jerinex.bot.client;

import com.jerinex.bot.config.BotConfig;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

public final class SettingsScreen extends Screen {
    public SettingsScreen() {
        super(Text.literal("Jerinex Bot Settings"));
    }

    @Override
    protected void init() {
        int x = width / 2 - 105;
        int y = height / 4;

        addToggle(x, y, "Status messages", "show-status-messages");
        addToggle(x, y + 26, "Debug logging", "debug-logging");
        addToggle(x, y + 52, "Show name tags", "show-name-tags");

        addDrawableChild(ButtonWidget.builder(Text.literal("Close"), button -> close())
            .dimensions(x, y + 92, 210, 20).build());
    }

    private void addToggle(int x, int y, String label, String key) {
        addDrawableChild(ButtonWidget.builder(buttonText(label, key), button -> {
            BotConfig.toggle(key);
            button.setMessage(buttonText(label, key));
        }).dimensions(x, y, 210, 20).build());
    }

    private Text buttonText(String label, String key) {
        return Text.literal(label + ": " + (BotConfig.value(key) ? "ON" : "OFF"));
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 24, 0xFFFFFF);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
