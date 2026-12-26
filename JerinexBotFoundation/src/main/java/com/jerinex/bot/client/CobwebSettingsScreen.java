package com.jerinex.bot.client;

import com.jerinex.bot.config.CobwebConfig;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

public final class CobwebSettingsScreen extends Screen {
    private String difficulty = "easy";
    private static final int[] STUN_CHANCES = {10, 35, 50, 75, 85, 100};

    public CobwebSettingsScreen() {
        super(Text.literal("Cobweb System"));
    }

    @Override
    protected void init() {
        clearChildren();
        int left = width / 2 - 155;
        int right = width / 2 + 5;
        addDrawableChild(ButtonWidget.builder(Text.literal("Difficulty: " + difficulty.toUpperCase()), b -> {
            difficulty = switch (difficulty) { case "easy" -> "medium"; case "medium" -> "hard"; default -> "easy"; };
            init();
        }).dimensions(width / 2 - 100, 42, 200, 20).build());

        CobwebConfig.Profile p = CobwebConfig.forDifficulty(difficulty);
        addToggle(left, 72, "Hitweb", "hitweb", p.hitweb);
        addDrawableChild(ButtonWidget.builder(Text.literal("Hitweb chance: " + p.hitwebChance + "%"), b -> {
            int next = p.hitwebChance >= 100 ? 50 : p.hitwebChance + 5;
            CobwebConfig.setChance(difficulty, "hitweb", next); init();
        }).dimensions(right, 72, 150, 20).build());

        addToggle(left, 96, "Stun Web", "stunweb", p.stunWeb);
        addDrawableChild(ButtonWidget.builder(Text.literal("Stun chance: " + p.stunWebChance + "%"), b -> {
            int index = 0;
            for (int i = 0; i < STUN_CHANCES.length; i++) if (STUN_CHANCES[i] == p.stunWebChance) index = i;
            CobwebConfig.setChance(difficulty, "stunweb", STUN_CHANCES[(index + 1) % STUN_CHANCES.length]); init();
        }).dimensions(right, 96, 150, 20).build());

        addToggle(left, 120, "Headweb", "headweb", p.headweb);
        addToggle(right, 120, "Counterweb", "counterweb", p.counterweb);
        addToggle(left, 144, "Predict Web", "predictweb", p.predictWeb);
        addToggle(right, 144, "Web Bubble", "webbubble", p.webBubble);
        addToggle(left, 168, "Pressure Plate", "pressureplate", p.pressurePlateWebbing);
        addToggle(right, 168, "Watering Away", "watering", p.wateringAway);

        addDrawableChild(ButtonWidget.builder(Text.literal("Close"), b -> close())
            .dimensions(width / 2 - 100, 204, 200, 20).build());
    }

    private void addToggle(int x, int y, String label, String key, boolean enabled) {
        addDrawableChild(ButtonWidget.builder(Text.literal(label + ": " + (enabled ? "ON" : "OFF")), b -> {
            CobwebConfig.toggle(difficulty, key);
            init();
        }).dimensions(x, y, 150, 20).build());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 20, 0xFFFFFF);
        context.drawCenteredTextWithShadow(textRenderer, Text.literal("White text · independent Easy / Medium / Hard profiles"),
            width / 2, 30, 0xFFFFFF);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override
    public boolean shouldPause() { return false; }
}
