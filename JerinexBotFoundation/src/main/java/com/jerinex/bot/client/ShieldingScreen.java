package com.jerinex.bot.client;

import com.jerinex.bot.config.BotConfig;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

public final class ShieldingScreen extends Screen {
    public ShieldingScreen() { super(Text.literal("Shielding")); }

    @Override
    protected void init() {
        int x = width / 2 - 110;
        int y = 78;
        addToggle(x, y, "Shielding", "shielding");
        addToggle(x, y + 32, "First Encounter Shielding", "first-encounter-shielding");
        addToggle(x, y + 64, "Shield Break", "auto-shield-break");
        addToggle(x, y + 96, "Stun", "stun");
        addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b ->
            client.setScreen(new PvpMenuScreen())).dimensions(x, height - 34, 104, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Close"), b -> close())
            .dimensions(x + 116, height - 34, 104, 20).build());
    }

    private void addToggle(int x, int y, String label, String key) {
        addDrawableChild(ButtonWidget.builder(toggleText(label, key), b -> {
            BotConfig.toggle(key);
            if (client != null && client.player != null) {
                client.player.networkHandler.sendChatCommand("bot pvp set " + key + " " + BotConfig.value(key));
            }
            b.setMessage(toggleText(label, key));
        }).dimensions(x, y, 220, 24).build());
    }

    private Text toggleText(String label, String key) {
        return Text.literal(label + ": " + (BotConfig.value(key) ? "ON" : "OFF"))
            .formatted(Formatting.GOLD);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 28, 0xD2A66D);
        context.drawItem(new ItemStack(Items.SHIELD), width / 2 - 8, 46);
        context.drawCenteredTextWithShadow(textRenderer,
            Text.literal("Offhand priority, defensive timing and axe counters").formatted(Formatting.GOLD),
            width / 2, 66, 0xB58A58);
        super.render(context, mouseX, mouseY, delta);
    }

    @Override public boolean shouldPause() { return false; }
}
