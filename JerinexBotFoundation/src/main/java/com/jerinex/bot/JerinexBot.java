package com.jerinex.bot;

import com.jerinex.bot.bot.BotManager;
import com.jerinex.bot.bot.BotAiController;
import com.jerinex.bot.command.BotCommands;
import com.jerinex.bot.config.BotConfig;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class JerinexBot implements ModInitializer {
    public static final String MOD_ID = "jerinexbot";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        BotConfig.load();

        CommandRegistrationCallback.EVENT.register(
            (dispatcher, registryAccess, environment) ->
                BotCommands.register(dispatcher)
        );

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> BotManager.removeAll());
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            BotManager.tick(server);
            BotAiController.tick(server);
        });

        LOGGER.info("Jerinex Bot foundation loaded.");
    }
}
