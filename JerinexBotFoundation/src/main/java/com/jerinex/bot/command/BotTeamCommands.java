package com.jerinex.bot.command;

import com.jerinex.bot.bot.BotManager;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

public final class BotTeamCommands {
    private BotTeamCommands() {}

    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(literal("bot").then(literal("team")
            .then(literal("create").then(argument("team", StringArgumentType.word())
                .executes(ctx -> {
                    String name = safe(StringArgumentType.getString(ctx, "team"));
                    int result = run(ctx.getSource(), "team add " + name, "Created team.");
                    if (result > 0) run(ctx.getSource(), "team modify " + name + " friendlyFire false", "Disabled friendly fire for " + name + ".");
                    return result;
                })))
            .then(literal("delete").then(argument("team", StringArgumentType.word())
                .suggests((ctx, b) -> { ctx.getSource().getServer().getScoreboard().getTeamNames().forEach(b::suggest); return b.buildFuture(); })
                .executes(ctx -> run(ctx.getSource(), "team remove " + safe(StringArgumentType.getString(ctx, "team")), "Deleted team."))))
            .then(literal("join").then(argument("member", StringArgumentType.word())
                .suggests((ctx, b) -> { suggestMembers(ctx.getSource(), b); return b.buildFuture(); })
                .then(argument("team", StringArgumentType.word())
                    .suggests((ctx, b) -> { ctx.getSource().getServer().getScoreboard().getTeamNames().forEach(b::suggest); return b.buildFuture(); })
                    .executes(ctx -> {
                        String member = safe(StringArgumentType.getString(ctx, "member"));
                        String team = safe(StringArgumentType.getString(ctx, "team"));
                        run(ctx.getSource(), "team modify " + team + " friendlyFire false", "Disabled friendly fire for " + team + ".");
                        return run(ctx.getSource(), "team join " + team + " " + member, "Added " + member + " to " + team + ".");
                    }))))
            .then(literal("kick").then(argument("member", StringArgumentType.word())
                .suggests((ctx, b) -> { suggestMembers(ctx.getSource(), b); return b.buildFuture(); })
                .then(argument("team", StringArgumentType.word())
                    .suggests((ctx, b) -> { ctx.getSource().getServer().getScoreboard().getTeamNames().forEach(b::suggest); return b.buildFuture(); })
                    .executes(ctx -> {
                        String member = safe(StringArgumentType.getString(ctx, "member"));
                        String teamName = safe(StringArgumentType.getString(ctx, "team"));
                        return run(ctx.getSource(), "team leave " + member, "Removed " + member + " from team " + teamName + ".");
                    }))))
            .then(literal("join-near").then(argument("radius", DoubleArgumentType.doubleArg(0.0, 256.0))
                .then(argument("team", StringArgumentType.word())
                    .suggests((ctx, b) -> { ctx.getSource().getServer().getScoreboard().getTeamNames().forEach(b::suggest); return b.buildFuture(); })
                    .executes(ctx -> {
                        ServerCommandSource source = ctx.getSource();
                        double radius = DoubleArgumentType.getDouble(ctx, "radius");
                        String team = safe(StringArgumentType.getString(ctx, "team"));
                        run(source, "team modify " + team + " friendlyFire false", "Disabled friendly fire for " + team + ".");
                        int joined = 0;
                        for (ServerPlayerEntity player : source.getServer().getPlayerManager().getPlayerList()) {
                            if (player.squaredDistanceTo(source.getPosition()) <= radius * radius) {
                                int result = source.getServer().getCommandManager().getDispatcher().execute(
                                    "team join " + team + " " + safe(player.getName().getString()),
                                    source.getServer().getCommandSource());
                                if (result > 0) joined++;
                            }
                        }
                        int count = joined;
                        source.sendFeedback(() -> Text.literal("Added " + count + " nearby player/bot(s) to " + team + "."), false);
                        return joined;
                    }))))
        ));
    }

    private static void suggestMembers(ServerCommandSource source, com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        source.getServer().getPlayerManager().getPlayerList().forEach(p -> builder.suggest(p.getName().getString()));
        BotManager.all().forEach(p -> builder.suggest(p.getName().getString()));
    }

    private static int run(ServerCommandSource source, String command, String message) {
        try {
            int result = source.getServer().getCommandManager().getDispatcher().execute(command, source.getServer().getCommandSource());
            if (result > 0) source.sendFeedback(() -> Text.literal(message), false);
            return result;
        } catch (Exception e) {
            source.sendError(Text.literal("Team command failed: " + e.getMessage()));
            return 0;
        }
    }

    private static String safe(String value) {
        if (!value.matches("[A-Za-z0-9_]{1,16}")) throw new IllegalArgumentException("Names must use 1-16 letters, numbers, or underscores.");
        return value;
    }
}
