package com.jerinex.bot.command;

import com.jerinex.bot.config.BotConfig;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;

import static net.minecraft.server.command.CommandManager.literal;

public final class BotCommands {
    private BotCommands() {}

    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(
            literal("bot")
                .then(literal("settings")
                    .then(literal("show-status-messages")
                        .executes(context -> toggle(context.getSource(), "show-status-messages")))
                    .then(literal("debug-logging")
                        .executes(context -> toggle(context.getSource(), "debug-logging")))
                    .then(literal("show-name-tags")
                        .executes(context -> toggle(context.getSource(), "show-name-tags")))
                    .executes(context -> {
                        ServerCommandSource source = context.getSource();
                        source.sendFeedback(() -> Text.literal(
                            "Status messages: " + BotConfig.value("show-status-messages")
                            + " | Debug logging: " + BotConfig.value("debug-logging")
                            + " | Name tags: " + BotConfig.value("show-name-tags")
                        ), false);
                        return 1;
                    })
                )
                .then(literal("pvp")
                    .executes(context -> {
                        context.getSource().sendFeedback(
                            () -> Text.literal("PvP mechanics module is reserved for future work."),
                            false
                        );
                        return 1;
                    })
                )
        );
    }

    private static int toggle(ServerCommandSource source, String key) {
        if (!BotConfig.toggle(key)) return 0;
        source.sendFeedback(
            () -> Text.literal(key + " = " + BotConfig.value(key)),
            false
        );
        return 1;
    }
}
