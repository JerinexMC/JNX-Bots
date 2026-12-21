package com.jerinex.bot.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.minecraft.client.MinecraftClient;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public final class JerinexBotClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(
                literal("kits")
                    .executes(context -> {
                        MinecraftClient.getInstance().send(() ->
                            MinecraftClient.getInstance().setScreen(new KitsScreen())
                        );
                        return 1;
                    })
            )
        );

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(
                literal("botgui")
                    .then(literal("settings")
                        .then(literal("gui")
                            .executes(context -> {
                                MinecraftClient.getInstance().send(() ->
                                    MinecraftClient.getInstance().setScreen(new SettingsScreen())
                                );
                                return 1;
                            })
                        )
                    )
            )
        );
    }
}
