package com.jerinex.bot.client;

import com.jerinex.bot.config.BotConfig;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

public final class KitsScreen extends Screen {
    public KitsScreen() {
        super(Text.literal("JNX Kits"));
    }

    @Override
    protected void init() {
        int x = width / 2 - 110;
        int y = height / 4;
        addDrawableChild(ButtonWidget.builder(toggleText("Sword auto-target", "sword-auto-target"), button -> {
            BotConfig.toggle("sword-auto-target");
            button.setMessage(toggleText("Sword auto-target", "sword-auto-target"));
        }).dimensions(x, y, 220, 20).build());

        addDrawableChild(ButtonWidget.builder(toggleText("Sword auto-attack", "sword-auto-attack"), button -> {
            BotConfig.toggle("sword-auto-attack");
            button.setMessage(toggleText("Sword auto-attack", "sword-auto-attack"));
        }).dimensions(x, y + 26, 220, 20).build());

        addDrawableChild(ButtonWidget.builder(toggleText("Auto armor", "auto-armor"), button -> {
            BotConfig.toggle("auto-armor");
            button.setMessage(toggleText("Auto armor", "auto-armor"));
        }).dimensions(x, y + 104, 220, 20).build());

        addDrawableChild(ButtonWidget.builder(rangeText(), button -> {
            BotConfig.setSwordAutoAttackRange(BotConfig.get().swordAutoAttackRange + 0.5);
            button.setMessage(rangeText());
        }).dimensions(x, y + 52, 220, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Range -0.5 blocks"), button -> {
            BotConfig.setSwordAutoAttackRange(BotConfig.get().swordAutoAttackRange - 0.5);
            // Refresh this screen so the displayed range remains accurate.
            client.setScreen(new KitsScreen());
        }).dimensions(x, y + 78, 220, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Close"), button -> close())
            .dimensions(x, y + 134, 220, 20).build());
    }

    private Text toggleText(String label, String key) {
        return Text.literal(label + ": " + (BotConfig.value(key) ? "ON" : "OFF"));
    }

    private Text rangeText() {
        return Text.literal("Range +0.5 blocks (current: " + BotConfig.get().swordAutoAttackRange + ")");
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 24, 0xFFFFFF);
        context.drawCenteredTextWithShadow(textRenderer,
            Text.literal("Sword kit settings apply when the bot's inventory matches Sword kit rules."),
            width / 2, height / 4 + 164, 0xAAAAAA);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
