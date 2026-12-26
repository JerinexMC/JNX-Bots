package com.jerinex.bot.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.minecraft.client.MinecraftClient;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public final class JerinexBotClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {\n            dispatcher.register(literal("botgui").then(literal("cobweb").executes(context -> {\n                MinecraftClient.getInstance().send(() -> MinecraftClient.getInstance().setScreen(new CobwebSettingsScreen()));\n                return 1;\n            })));
            dispatcher.register(
                literal("botgui")
                    .then(literal("pvp")
                            .executes(context -> {
                                MinecraftClient.getInstance().send(() ->
                                    MinecraftClient.getInstance().setScreen(new PvpMenuScreen()));
                                return 1;
                            }))
            );
            dispatcher.register(
                literal("botgui")
                    .then(literal("settings")
                        .then(literal("gui")
                            .executes(context -> {
                                MinecraftClient.getInstance().send(() ->
                                    MinecraftClient.getInstance().setScreen(new SettingsScreen()));
                                return 1;
                            })))
            );
        });
    }
}