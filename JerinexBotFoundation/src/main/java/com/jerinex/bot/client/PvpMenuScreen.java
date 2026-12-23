package com.jerinex.bot.client;

import com.jerinex.bot.config.BotConfig;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Formatting;

public final class PvpMenuScreen extends Screen {
    public PvpMenuScreen() { super(Text.literal("JNX PvP Training")); }

    @Override
    protected void init() {
        int x = width / 2 - 105;
        int y = height / 2 - 20;
        addDrawableChild(ButtonWidget.builder(Text.literal("Combat").formatted(Formatting.GOLD, Formatting.BOLD), b ->
            client.setScreen(new CombatScreen())).dimensions(x, y - 48, 210, 38).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Movement").formatted(Formatting.GOLD, Formatting.BOLD), b ->
            client.setScreen(new MovementScreen())).dimensions(x, y, 210, 38).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Healing").formatted(Formatting.YELLOW, Formatting.BOLD), b ->
            client.setScreen(new HealingScreen())).dimensions(x, y + 48, 210, 38).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Close"), b -> close())
            .dimensions(x, y + 96, 210, 20).build());
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 28, 0xFFFFFF);
        context.drawItem(new ItemStack(Items.DIAMOND_SWORD), width / 2 - 118, height / 2 - 52);
        context.drawItem(new ItemStack(Items.DIAMOND_BOOTS), width / 2 - 118, height / 2 - 4);
        context.drawItem(new ItemStack(Items.GOLDEN_APPLE), width / 2 - 118, height / 2 + 44);
        context.drawCenteredTextWithShadow(textRenderer,
            Text.literal("Bot-only PvP training settings"), width / 2, 48, 0xAAAAAA);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override public boolean shouldPause() { return false; }

    private static final class HealingScreen extends Screen {
        HealingScreen() { super(Text.literal("Healing Settings")); }
        @Override
        protected void init() {
            int x = width / 2 - 125;
            addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b ->
                client.setScreen(new PvpMenuScreen())).dimensions(x, height - 34, 120, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("Close"), b -> close())
                .dimensions(x + 130, height - 34, 120, 20).build());
        }
        @Override
        public void render(DrawContext context, int mouseX, int mouseY, float delta) {
            renderBackground(context, mouseX, mouseY, delta);
            context.drawItem(new ItemStack(Items.GOLDEN_APPLE), width / 2 - 8, 48);
            context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 28, 0xFFFFFF);
            context.drawCenteredTextWithShadow(textRenderer,
                Text.literal("Sword kit healing is active").formatted(Formatting.YELLOW), width / 2, 94, 0xFFFF55);
            context.drawCenteredTextWithShadow(textRenderer,
                Text.literal("Golden apples are always preferred"), width / 2, 122, 0xFFFFFF);
            context.drawCenteredTextWithShadow(textRenderer,
                Text.literal("Disengage Heal  |  Universal Heal"), width / 2, 148, 0xFFFFFF);
            context.drawCenteredTextWithShadow(textRenderer,
                Text.literal("Eating finishes before the bot re-engages"), width / 2, 174, 0xAAAAAA);
            super.render(context, mouseX, mouseY, delta);
        }
        @Override public boolean shouldPause() { return false; }
    }

    private static final class CombatScreen extends Screen {
        CombatScreen() { super(Text.literal("Combat Settings")); }

        @Override
        protected void init() {
            int x = width / 2 - 105;
            int y = 72;
            addToggle(x, y, "Sword Auto-Target", "sword-auto-target");
            addToggle(x, y + 28, "Sword Auto-Attack", "sword-auto-attack");
            addToggle(x, y + 56, "Auto Armor", "auto-armor");
            addToggle(x, y + 84, "Target Other Bots", "target-bots");
            addDrawableChild(ButtonWidget.builder(rangeText(), b -> {
                double next = BotConfig.get().swordAutoAttackRange >= 6.0 ? 2.0
                    : Math.round((BotConfig.get().swordAutoAttackRange + 0.5) * 10.0) / 10.0;
                BotConfig.setSwordAutoAttackRange(next);
                sync("bot pvp sword-range " + next);
                b.setMessage(rangeText());
            }).dimensions(x, y + 112, 210, 20).build());
            addDrawableChild(ButtonWidget.builder(distanceText(), b -> {
                double current = BotConfig.get().maxTargetDistance;
                double next = current >= 128.0 ? 16.0 : current >= 64.0 ? 128.0 : current >= 48.0 ? 64.0
                    : current >= 32.0 ? 48.0 : 32.0;
                BotConfig.setMaxTargetDistance(next);
                sync("bot pvp target-distance " + next);
                b.setMessage(distanceText());
            }).dimensions(x, y + 140, 210, 20).build());
            addToggle(x, y + 168, "Status Messages", "show-status-messages");
            addToggle(x, y + 196, "Debug Logging", "debug-logging");
            addToggle(x, y + 224, "Show Name Tags", "show-name-tags");
            addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b ->
                client.setScreen(new PvpMenuScreen())).dimensions(x, height - 34, 100, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("Close"), b -> close())
                .dimensions(x + 110, height - 34, 100, 20).build());
        }

        private void addToggle(int x, int y, String label, String key) {
            addDrawableChild(ButtonWidget.builder(toggleText(label, key), b -> {
                BotConfig.toggle(key);
                sync("bot pvp set " + key + " " + BotConfig.value(key));
                b.setMessage(toggleText(label, key));
            }).dimensions(x, y, 210, 20).build());
        }
        private Text toggleText(String label, String key) {
            return Text.literal(label + ": " + (BotConfig.value(key) ? "ON" : "OFF"));
        }
        private Text rangeText() { return Text.literal("Sword Range: " + BotConfig.get().swordAutoAttackRange); }
        private Text distanceText() { return Text.literal("Max Target Distance: " + BotConfig.get().maxTargetDistance); }
        private void sync(String command) {
            if (client != null && client.player != null) client.player.networkHandler.sendChatCommand(command);
        }
        @Override public void render(DrawContext context, int mouseX, int mouseY, float delta) {
            renderBackground(context, mouseX, mouseY, delta);
            context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 28, 0xFFFFFF);
            super.render(context, mouseX, mouseY, delta);
        }
        @Override public boolean shouldPause() { return false; }
    }

    private static final class MovementScreen extends Screen {
        MovementScreen() { super(Text.literal("Movement Settings")); }

        @Override
        protected void init() {
            int left = width / 2 - 214;
            int right = width / 2 + 4;
            int top = 48;
            addToggle(left, top, "Strafing", "strafing");
            addTap(left, top + 25, "W Tap", "w");
            addTap(left, top + 50, "S Tap", "s");
            addTap(left, top + 75, "A Tap", "a");
            addTap(left, top + 100, "D Tap", "d");
            addToggle(left, top + 125, "P-crit", "p-crit");
            addToggle(right, top, "Uppercut", "uppercut");
            addToggle(right, top + 25, "Side Hits", "side-hits");
            addToggle(right, top + 50, "Jukes", "jukes");
            addToggle(right, top + 75, "Backaway Juke", "backaway-juke");
            addToggle(right, top + 100, "Hit Select", "hit-select");
            addToggle(right, top + 125, "Jump Reset", "jump-reset");
            addMode(right, top + 150);
            addBackawayDuration(right, top + 175);
            addToggle(left, top + 150, "Falling Sprint Hit Tech", "falling-sprint-hit-tech");
            addToggle(left, top + 175, "Disengaging", "disengaging");
            addToggle(left, top + 200, "Backstab", "backstab");
            addToggle(left, top + 225, "Sneakhit", "sneak-hit");
            addToggle(left, top + 250, "Strafing Aim Miss", "strafing-aim-miss");
            addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b ->
                client.setScreen(new PvpMenuScreen())).dimensions(width / 2 - 105, height - 34, 100, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("Close"), b -> close())
                .dimensions(width / 2 + 5, height - 34, 100, 20).build());
        }

        private void addToggle(int x, int y, String label, String key) {
            addDrawableChild(ButtonWidget.builder(toggleText(label, key), b -> {
                BotConfig.toggle(key);
                sync("bot pvp set " + key + " " + BotConfig.value(key));
                b.setMessage(toggleText(label, key));
            }).dimensions(x, y, 210, 20).build());
        }

        private void addTap(int x, int y, String label, String tap) {
            String key = tap + "-tap";
            addDrawableChild(ButtonWidget.builder(tapText(label, tap, key), b -> {
                BotConfig.toggle(key);
                sync("bot pvp set " + key + " " + BotConfig.value(key));
                b.setMessage(tapText(label, tap, key));
            }).dimensions(x, y, 112, 20).build());
            addDrawableChild(ButtonWidget.builder(tapDurationText(tap), b -> {
                int next = tapTicks(tap) >= 5 ? 1 : tapTicks(tap) + 1;
                BotConfig.setTapTicks(tap, next);
                sync("bot pvp tap " + tap + " " + next);
                b.setMessage(tapDurationText(tap));
            }).dimensions(x + 116, y, 94, 20).build());
        }

        private void addBackawayDuration(int x, int y) {
            addDrawableChild(ButtonWidget.builder(backawayText(), b -> {
                int min = BotConfig.get().backawayMinTicks;
                int next = min >= 5 ? 3 : min + 1;
                int max = BotConfig.get().backawayMaxTicks;
                BotConfig.setBackawayRange(next, max);
                sync("bot pvp backaway " + next + " " + max);
                b.setMessage(backawayText());
            }).dimensions(x, y, 210, 20).build());
        }

        private void addMode(int x, int y) {
            addDrawableChild(ButtonWidget.builder(modeText(), b -> {
                String mode = BotConfig.get().jumpResetMode;
                String next = mode.equals("SMART") ? "RANDOM" : mode.equals("RANDOM") ? "ALWAYS" : "SMART";
                BotConfig.setJumpResetMode(next);
                sync("bot pvp jump-reset-mode " + next.toLowerCase(java.util.Locale.ROOT));
                b.setMessage(modeText());
            }).dimensions(x, y, 210, 20).build());
        }

        private void sync(String command) {
            if (client != null && client.player != null) {
                client.player.networkHandler.sendChatCommand(command);
            }
        }

        private Text toggleText(String label, String key) {
            return Text.literal(label + ": " + (BotConfig.value(key) ? "ON" : "OFF"));
        }
        private Text tapText(String label, String tap, String key) {
            return Text.literal(label + ": " + (BotConfig.value(key) ? "ON" : "OFF"));
        }
        private Text tapDurationText(String tap) {
            return Text.literal(tap.toUpperCase() + ": " + tapTicks(tap) + "t");
        }
        private int tapTicks(String tap) {
            return switch (tap) {
                case "w" -> BotConfig.get().wTapTicks;
                case "s" -> BotConfig.get().sTapTicks;
                case "a" -> BotConfig.get().aTapTicks;
                default -> BotConfig.get().dTapTicks;
            };
        }
        private Text modeText() { return Text.literal("Jump Reset Mode: " + BotConfig.get().jumpResetMode); }
        private Text backawayText() {
            return Text.literal("Backaway Duration: " + BotConfig.get().backawayMinTicks + "-" + BotConfig.get().backawayMaxTicks + "t");
        }

        @Override
        public void render(DrawContext context, int mouseX, int mouseY, float delta) {
            renderBackground(context, mouseX, mouseY, delta);
            context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 22, 0xFFFFFF);
            context.drawCenteredTextWithShadow(textRenderer,
                Text.literal("Tap durations cycle from 1 to 5 ticks"), width / 2, 36, 0xAAAAAA);
            super.render(context, mouseX, mouseY, delta);
        }
        @Override public boolean shouldPause() { return false; }
    }
}