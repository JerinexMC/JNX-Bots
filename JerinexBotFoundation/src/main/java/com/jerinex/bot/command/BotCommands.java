package com.jerinex.bot.command;

import com.jerinex.bot.bot.BotManager;
import com.jerinex.bot.bot.BotKitManager;
import com.jerinex.bot.config.BotConfig;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.server.network.ServerPlayerEntity;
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
                        .executes(context -> spawn(context.getSource(), StringArgumentType.getString(context, "name"), "default"))
                        .then(literal("easy").executes(context -> spawn(context.getSource(), StringArgumentType.getString(context, "name"), "easy")))
                        .then(literal("normal").executes(context -> spawn(context.getSource(), StringArgumentType.getString(context, "name"), "normal")))
                        .then(literal("medium").executes(context -> spawn(context.getSource(), StringArgumentType.getString(context, "name"), "medium")))
                        .then(literal("hard").executes(context -> spawn(context.getSource(), StringArgumentType.getString(context, "name"), "hard")))
                    )
                )
                .then(literal("difficulty")
                    .then(literal("player")
                        .then(argument("name", StringArgumentType.word())
                            .then(argument("difficulty", StringArgumentType.word())
                                .suggests((context, builder) -> {
                                    builder.suggest("easy"); builder.suggest("medium"); builder.suggest("hard"); builder.suggest("default");
                                    return builder.buildFuture();
                                })
                                .executes(context -> {
                                    String name = StringArgumentType.getString(context, "name");
                                    String difficulty = StringArgumentType.getString(context, "difficulty");
                                    if (!BotManager.setDifficulty(name, difficulty)) {
                                        context.getSource().sendError(Text.literal("Bot not found, or difficulty must be easy, medium, hard, or default."));
                                        return 0;
                                    }
                                    context.getSource().sendFeedback(() -> Text.literal(name + " difficulty changed to " + difficulty + " immediately."), false);
                                    return 1;
                                })))))
                .then(literal("register")
                    .then(argument("name", StringArgumentType.word())
                        .suggests((context, builder) -> {
                            context.getSource().getServer().getPlayerManager().getPlayerList().forEach(p -> builder.suggest(p.getName().getString()));
                            return builder.buildFuture();
                        })
                        .executes(context -> {
                            String name = StringArgumentType.getString(context, "name");
                            ServerPlayerEntity player = BotManager.registerExisting(name, context.getSource().getServer());
                            if (player == null) {
                                context.getSource().sendError(Text.literal("No online player named " + name + " was found to register."));
                                return 0;
                            }
                            context.getSource().sendFeedback(() -> Text.literal("Registered existing HeroBot player as JNX bot: " + name), false);
                            return 1;
                        })
                    )
                )
                .then(literal("despawn")
                    .then(argument("name", StringArgumentType.word())
                        .suggests((context, builder) -> { BotManager.all().forEach(p -> builder.suggest(p.getName().getString())); return builder.buildFuture(); })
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
                        var pending = BotManager.pendingNames();
                        if (bots.isEmpty() && pending.isEmpty()) {
                            context.getSource().sendFeedback(() -> Text.literal("No JNX bots are currently spawned."), false);
                        } else {
                            if (!bots.isEmpty()) {
                                String names = bots.stream().map(bot -> bot.getName().getString())
                                    .collect(java.util.stream.Collectors.joining(", "));
                                context.getSource().sendFeedback(() -> Text.literal("Registered JNX bots: " + names), false);
                            }
                            if (!pending.isEmpty()) {
                                context.getSource().sendFeedback(() -> Text.literal("Waiting for HeroBot registration: " + String.join(", ", pending)), false);
                            }
                        }
                        return bots.size() + pending.size();
                    })
                )
                .then(literal("kit")
                    .then(literal("create")
                        .then(argument("kit", StringArgumentType.word())
                            .executes(context -> {
                                ServerPlayerEntity player = context.getSource().getPlayer();
                                if (player == null) {
                                    context.getSource().sendError(Text.literal("Run this command as a player while holding the inventory you want to copy."));
                                    return 0;
                                }
                                String kit = StringArgumentType.getString(context, "kit");
                                if (BotKitManager.isBuiltIn(kit)) {
                                    context.getSource().sendError(Text.literal("That name is reserved for a built-in kit."));
                                    return 0;
                                }
                                if (!BotKitManager.create(kit, player, context.getSource().getServer())) {
                                    context.getSource().sendError(Text.literal("Could not save kit '" + kit + "'. Check the server log for the serialization error."));
                                    return 0;
                                }
                                context.getSource().sendFeedback(() -> Text.literal("Saved your complete inventory as kit '" + kit + "'."), false);
                                return 1;
                            })
                        )
                    )
                    .then(literal("give")
                        .then(argument("bot", StringArgumentType.word())
                            .suggests((context, builder) -> {
                                BotManager.all().forEach(p -> builder.suggest(p.getName().getString()));
                                context.getSource().getServer().getPlayerManager().getPlayerList().forEach(p -> builder.suggest(p.getName().getString()));
                                return builder.buildFuture();
                            })
                            .then(argument("kit", StringArgumentType.word())
                                .suggests((context, builder) -> {
                                    BotKitManager.names().forEach(builder::suggest);
                                    return builder.buildFuture();
                                })
                                .executes(context -> {
                                    String botName = StringArgumentType.getString(context, "bot");
                                    String kit = StringArgumentType.getString(context, "kit");
                                    ServerPlayerEntity recipient = BotManager.get(botName);
                                    if (recipient == null) {
                                        recipient = context.getSource().getServer().getPlayerManager().getPlayer(botName);
                                    }
                                    if (recipient == null) {
                                        context.getSource().sendError(Text.literal("No online player named " + botName + " was found."));
                                        return 0;
                                    }
                                    if (!BotKitManager.exists(kit)) {
                                        context.getSource().sendError(Text.literal("Unknown kit '" + kit + "'. Available: " + String.join(", ", BotKitManager.names())));
                                        return 0;
                                    }
                                    if (!BotKitManager.give(kit, recipient, context.getSource().getServer())) {
                                        context.getSource().sendError(Text.literal("Kit '" + kit + "' exists but could not be decoded. Check server log."));
                                        return 0;
                                    }
                                    context.getSource().sendFeedback(() -> Text.literal("Gave kit '" + kit + "' to " + botName + "."), false);
                                    return 1;
                                })
                            )
                        )
                    )
                    .then(literal("give-near")
                        .then(argument("distance", DoubleArgumentType.doubleArg(0.0, 128.0))
                            .then(argument("kit", StringArgumentType.word())
                                .suggests((context, builder) -> {
                                    BotKitManager.names().forEach(builder::suggest);
                                    return builder.buildFuture();
                                })
                                .executes(context -> {
                                    double distance = DoubleArgumentType.getDouble(context, "distance");
                                    String kit = StringArgumentType.getString(context, "kit");
                                    var bots = BotManager.all().stream()
                                        .filter(bot -> bot.squaredDistanceTo(context.getSource().getPosition()) <= distance * distance)
                                        .toList();
                                    if (bots.isEmpty()) {
                                        context.getSource().sendError(Text.literal("No registered JNX bots are within " + distance + " blocks."));
                                        return 0;
                                    }
                                    if (!BotKitManager.isBuiltIn(kit) && !BotKitManager.names().contains(kit.toLowerCase(java.util.Locale.ROOT))) {
                                        context.getSource().sendError(Text.literal("Unknown kit '" + kit + "'."));
                                        return 0;
                                    }
                                    int applied = 0;
                                    for (ServerPlayerEntity bot : bots) {
                                        if (BotKitManager.give(kit, bot, context.getSource().getServer())) applied++;
                                    }
                                    int count = applied;
                                    context.getSource().sendFeedback(() -> Text.literal("Gave kit '" + kit + "' to " + count + " nearby bot(s)."), false);
                                    return applied;
                                })
                            )
                        )
                    )
                    .then(literal("delete")
                        .then(argument("kit", StringArgumentType.word())
                            .suggests((context, builder) -> {
                                BotKitManager.names().forEach(builder::suggest);
                                return builder.buildFuture();
                            })
                            .executes(context -> {
                                String kit = StringArgumentType.getString(context, "kit");
                                if (BotKitManager.isBuiltIn(kit)) {
                                    context.getSource().sendError(Text.literal("Built-in kits cannot be deleted."));
                                    return 0;
                                }
                                if (!BotKitManager.delete(kit)) {
                                    context.getSource().sendError(Text.literal("Custom kit '" + kit + "' was not found."));
                                    return 0;
                                }
                                context.getSource().sendFeedback(() -> Text.literal("Deleted kit '" + kit + "'."), false);
                                return 1;
                            })
                        )
                    )
                )
                .then(literal("target")
                    .then(argument("bot", StringArgumentType.word())
                        .then(argument("player", StringArgumentType.word())
                            .executes(context -> {
                                String botName = StringArgumentType.getString(context, "bot");
                                String playerName = StringArgumentType.getString(context, "player");
                                ServerPlayerEntity bot = BotManager.get(botName);
                                ServerPlayerEntity target = context.getSource().getServer().getPlayerManager().getPlayer(playerName);
                                if (bot == null || target == null || bot == target
                                    || !com.jerinex.bot.bot.BotAiController.isCombatTargetAllowed(target)
                                    || (BotManager.get(target.getName().getString()) != null
                                        && !BotConfig.forBot(botName).targetBots)) {
                                    context.getSource().sendError(Text.literal("Bot or target player was not found."));
                                    return 0;
                                }
                                com.jerinex.bot.bot.BotAiController.setTarget(botName, target);
                                context.getSource().sendFeedback(() -> Text.literal(botName + " is now following " + playerName + "."), false);
                                return 1;
                            })
                        )
                        .then(literal("clear")
                            .executes(context -> {
                                String botName = StringArgumentType.getString(context, "bot");
                                if (BotManager.get(botName) == null) {
                                    context.getSource().sendError(Text.literal("No bot named " + botName + " is registered."));
                                    return 0;
                                }
                                com.jerinex.bot.bot.BotAiController.clearTarget(botName);
                                context.getSource().sendFeedback(() -> Text.literal("Cleared target for " + botName + "."), false);
                                return 1;
                            })
                        )
                    )
                )
                .then(literal("ping")
                    .then(argument("name", StringArgumentType.word())
                        .suggests((context, builder) -> {
                            BotManager.all().forEach(bot -> builder.suggest(bot.getName().getString()));
                            return builder.buildFuture();
                        })
                        .executes(context -> {
                            String name = StringArgumentType.getString(context, "name");
                            ServerPlayerEntity bot = BotManager.get(name);
                            if (bot == null) {
                                context.getSource().sendError(Text.literal("No registered bot named " + name + "."));
                                return 0;
                            }
                            Integer ping = BotManager.fakeTabLatency(bot.getUuid());
                            context.getSource().sendFeedback(() -> Text.literal(name + " TAB ping: " + (ping == null ? "not available" : ping + " ms")), false);
                            return 1;
                        })))
                .then(literal("macecd")
                    .then(argument("seconds", IntegerArgumentType.integer(0, 3600))
                        .executes(context -> {
                            int seconds = IntegerArgumentType.getInteger(context, "seconds");
                            BotConfig.setMaceCooldownSeconds(seconds);
                            context.getSource().sendFeedback(() -> Text.literal("Mace cooldown set to " + seconds + " second(s)."), false);
                            return 1;
                        })))
                .then(literal("cartcd")
                    .then(argument("seconds", IntegerArgumentType.integer(0, 3600))
                        .executes(context -> {
                            int seconds = IntegerArgumentType.getInteger(context, "seconds");
                            BotConfig.setCartCooldownSeconds(seconds);
                            context.getSource().sendFeedback(() -> Text.literal("Cart cooldown set to " + seconds + " second(s)."), false);
                            return 1;
                        })))
                .then(literal("settings")
                    .then(literal("combat")
                        .then(argument("enabled", BoolArgumentType.bool())
                            .executes(context -> {
                                boolean enabled = BoolArgumentType.getBool(context, "enabled");
                                BotConfig.setToggle("combat", enabled);
                                context.getSource().sendFeedback(() -> Text.literal("Combat AI = " + enabled), false);
                                return 1;
                            })))
                    .then(literal("show-status-messages")
                        .executes(context -> toggle(context.getSource(), "show-status-messages")))
                    .then(literal("debug-logging")
                        .executes(context -> toggle(context.getSource(), "debug-logging")))
                    .then(literal("show-name-tags")
                        .executes(context -> toggle(context.getSource(), "show-name-tags")))
                    .then(literal("auto-target")
                        .executes(context -> toggle(context.getSource(), "sword-auto-target")))
                    .then(literal("auto-attack")
                        .executes(context -> toggle(context.getSource(), "sword-auto-attack")))
                    .then(literal("auto-armor")
                        .executes(context -> toggle(context.getSource(), "auto-armor")))
                    .then(literal("auto-pots")
                        .then(argument("enabled", BoolArgumentType.bool())
                            .executes(context -> {
                                boolean enabled = BoolArgumentType.getBool(context, "enabled");
                                BotConfig.setToggle("auto-pots", enabled);
                                context.getSource().sendFeedback(() -> Text.literal("Auto Pots = " + enabled), false);
                                return 1;
                            })))
                    .then(literal("revenge").then(argument("enabled",BoolArgumentType.bool()).executes(context->{boolean enabled=BoolArgumentType.getBool(context,"enabled");BotConfig.setToggle("revenge",enabled);context.getSource().sendFeedback(()->Text.literal("Revenge = "+enabled),false);return 1;})))
                    .then(literal("shielding").then(argument("enabled",BoolArgumentType.bool()).executes(context->{boolean enabled=BoolArgumentType.getBool(context,"enabled");BotConfig.setToggle("shielding",enabled);context.getSource().sendFeedback(()->Text.literal("Shielding = "+enabled),false);return 1;})))
                    .then(literal("first-encounter-shielding").then(argument("enabled",BoolArgumentType.bool()).executes(context->{boolean enabled=BoolArgumentType.getBool(context,"enabled");BotConfig.setToggle("first-encounter-shielding",enabled);context.getSource().sendFeedback(()->Text.literal("First Encounter Shielding = "+enabled),false);return 1;})))
                    .then(literal("auto-shield-break").then(argument("enabled",BoolArgumentType.bool()).executes(context->{boolean enabled=BoolArgumentType.getBool(context,"enabled");BotConfig.setToggle("auto-shield-break",enabled);context.getSource().sendFeedback(()->Text.literal("Auto Shield Break = "+enabled),false);return 1;})))
                    .then(literal("bunnyhop").then(argument("enabled",BoolArgumentType.bool()).executes(context->{boolean enabled=BoolArgumentType.getBool(context,"enabled");BotConfig.setToggle("bunnyhop",enabled);context.getSource().sendFeedback(()->Text.literal("Bunnyhop = "+enabled),false);return 1;})))
                    .then(literal("sword-range")
                        .then(argument("blocks", DoubleArgumentType.doubleArg(2.0, 6.0))
                            .executes(context -> {
                                double value = DoubleArgumentType.getDouble(context, "blocks");
                                BotConfig.setSwordAutoAttackRange(value);
                                context.getSource().sendFeedback(() -> Text.literal("Sword auto-attack range = " + value + " blocks"), false);
                                return 1;
                            })))
                    .executes(context -> {
                        ServerCommandSource source = context.getSource();
                        source.sendFeedback(() -> Text.literal(
                            "Combat AI: " + BotConfig.value("combat")
                            + " | Status messages: " + BotConfig.value("show-status-messages")
                            + " | Debug logging: " + BotConfig.value("debug-logging")
                            + " | Name tags: " + BotConfig.value("show-name-tags")
                            + " | Sword auto-target: " + BotConfig.value("sword-auto-target")
                            + " | Sword auto-attack: " + BotConfig.value("sword-auto-attack")
                            + " | Auto armor: " + BotConfig.value("auto-armor")
                            + " | Revenge: " + BotConfig.value("revenge")
                        ), false);
                        return 1;
                    })
                )
                .then(literal("pvp")
                    .then(literal("set")
                        .then(argument("key", StringArgumentType.word())
                            .then(argument("enabled", BoolArgumentType.bool())
                                .executes(context -> {
                                    String key = StringArgumentType.getString(context, "key");
                                    boolean enabled = BoolArgumentType.getBool(context, "enabled");
                                    BotConfig.setToggle(key, enabled);
                                    context.getSource().sendFeedback(() -> Text.literal("PvP setting " + key + " = " + enabled), false);
                                    return 1;
                                }))))
                    .then(literal("sword-range")
                        .then(argument("blocks", DoubleArgumentType.doubleArg(2.0, 6.0))
                            .executes(context -> {
                                double value = DoubleArgumentType.getDouble(context, "blocks");
                                BotConfig.setSwordAutoAttackRange(value);
                                context.getSource().sendFeedback(() -> Text.literal("Sword range = " + value), false);
                                return 1;
                            })))
                    .then(literal("target-distance")
                        .then(argument("blocks", DoubleArgumentType.doubleArg(4.0, 128.0))
                            .executes(context -> {
                                double value = DoubleArgumentType.getDouble(context, "blocks");
                                BotConfig.setMaxTargetDistance(value);
                                context.getSource().sendFeedback(() -> Text.literal("Maximum target distance = " + value), false);
                                return 1;
                            })))
                    .then(literal("tap")
                        .then(argument("tap", StringArgumentType.word())
                            .then(argument("ticks", IntegerArgumentType.integer(1, 5))
                                .executes(context -> {
                                    String tap = StringArgumentType.getString(context, "tap");
                                    int ticks = IntegerArgumentType.getInteger(context, "ticks");
                                    if (!tap.equals("w") && !tap.equals("s") && !tap.equals("a") && !tap.equals("d")) {
                                        context.getSource().sendError(Text.literal("Tap must be w, s, a, or d."));
                                        return 0;
                                    }
                                    BotConfig.setTapTicks(tap, ticks);
                                    context.getSource().sendFeedback(() -> Text.literal(tap.toUpperCase() + " tap duration = " + ticks + " ticks"), false);
                                    return 1;
                                }))))
                    .then(literal("jump-reset-mode")
                        .then(argument("mode", StringArgumentType.word())
                            .executes(context -> {
                                String mode = StringArgumentType.getString(context, "mode");
                                if (!mode.equalsIgnoreCase("smart") && !mode.equalsIgnoreCase("random") && !mode.equalsIgnoreCase("always")) {
                                    context.getSource().sendError(Text.literal("Mode must be smart, random, or always."));
                                    return 0;
                                }
                                BotConfig.setJumpResetMode(mode);
                                context.getSource().sendFeedback(() -> Text.literal("Jump reset mode = " + mode.toUpperCase()), false);
                                return 1;
                            })))
                    .then(literal("backaway")
                        .then(argument("min", IntegerArgumentType.integer(1, 20))
                            .then(argument("max", IntegerArgumentType.integer(1, 30))
                                .executes(context -> {
                                    int min = IntegerArgumentType.getInteger(context, "min");
                                    int max = IntegerArgumentType.getInteger(context, "max");
                                    if (max < min) {
                                        context.getSource().sendError(Text.literal("Maximum duration must be at least the minimum."));
                                        return 0;
                                    }
                                    BotConfig.setBackawayRange(min, max);
                                    context.getSource().sendFeedback(() -> Text.literal("Backaway juke duration = " + min + "-" + max + " ticks"), false);
                                    return 1;
                                }))))
                    .executes(context -> {
                        context.getSource().sendFeedback(
                            () -> Text.literal("PvP settings are stored on this server and apply only to registered JNX bots."),
                            false
                        );
                        return 1;
                    })
                )
        );
        BotTeamCommands.register(dispatcher);
        BotSpawnCommands.register(dispatcher);
    }

    private static int spawn(ServerCommandSource source, String name, String difficulty) {
        if (!name.matches("[A-Za-z0-9_]{1,16}")) {
            source.sendError(Text.literal("Bot names must be 1-16 letters, numbers, or underscores."));
            return 0;
        }
        try {
            ServerPlayerEntity spawned = BotManager.spawn(name, source, difficulty);
            String label = difficulty.equals("default") ? "general settings" : difficulty;
            if (spawned == null) {
                source.sendFeedback(() -> Text.literal("Spawn requested for " + name + " (" + label + "). Waiting for HeroBot registration."), false);
            } else {
                source.sendFeedback(() -> Text.literal("Spawned " + label + " bot: " + name), false);
            }
            return 1;
        } catch (Exception exception) {
            source.sendError(Text.literal("Could not spawn bot: " + exception.getMessage()));
            return 0;
        }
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
