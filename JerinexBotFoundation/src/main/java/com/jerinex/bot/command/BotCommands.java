package com.jerinex.bot.command;

import com.jerinex.bot.bot.BotManager;
import com.jerinex.bot.config.BotConfig;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

public final class BotCommands {
    private BotCommands() {}

    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(
            literal("bot")
                .then(literal("spawn")
                    .then(argument("name", StringArgumentType.word())
                        .executes(context -> {
                            ServerCommandSource source = context.getSource();
                            String name = StringArgumentType.getString(context, "name");
                            if (!name.matches("[A-Za-z0-9_]{1,16}")) {
                                source.sendError(Text.literal("Bot names must be 1-16 letters, numbers, or underscores."));
                                return 0;
                            }

                            try {
                                BotManager.spawn(name, source);
                                source.sendFeedback(() -> Text.literal("Spawned and registered bot: " + name), false);
                                return 1;
                            } catch (Exception exception) {
                                source.sendError(Text.literal("Could not spawn bot: " + exception.getMessage()));
                                return 0;
                            }
                        })
                    )
                )
                .then(literal("despawn")
                    .then(argument("name", StringArgumentType.word())
                        .executes(context -> {
                            String name = StringArgumentType.getString(context, "name");
                            try {
                                if (BotManager.remove(name) == null) {
                                    context.getSource().sendError(Text.literal("No bot named " + name + " is registered."));
                                    return 0;
                                }
                                context.getSource().sendFeedback(() -> Text.literal("Despawned bot: " + name), false);
                                return 1;
                            } catch (Exception exception) {
                                context.getSource().sendError(Text.literal("Could not despawn bot: " + exception.getMessage()));
                                return 0;
                            }
                        })
                    )
                )
                .then(literal("list")
                    .executes(context -> {
                        var bots = BotManager.all();
                        if (bots.isEmpty()) {
                            context.getSource().sendFeedback(() -> Text.literal("No JNX bots are currently spawned."), false);
                        } else {
                            String names = bots.stream().map(bot -> bot.getName().getString())
                                .collect(java.util.stream.Collectors.joining(", "));
                            context.getSource().sendFeedback(() -> Text.literal("JNX bots: " + names), false);
                        }
                        return bots.size();
                    })
                )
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
