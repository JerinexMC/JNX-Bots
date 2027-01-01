package com.jerinex.bot.command;

import com.jerinex.bot.bot.BotManager;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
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
            .then(literal("kit-give")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, b) -> { com.jerinex.bot.bot.BotKitManager.names().forEach(b::suggest); return b.buildFuture(); })
                    .then(argument("team", StringArgumentType.word())
                        .suggests((ctx, b) -> { ctx.getSource().getServer().getScoreboard().getTeamNames().forEach(b::suggest); return b.buildFuture(); })
                        .executes(ctx -> {
                            String kitName = safe(StringArgumentType.getString(ctx, "kit"));
                            String teamName = safe(StringArgumentType.getString(ctx, "team"));
                            if (!com.jerinex.bot.bot.BotKitManager.exists(kitName)) {
                                ctx.getSource().sendError(Text.literal("Unknown kit '" + kitName + "'."));
                                return 0;
                            }
                            var scoreboard = ctx.getSource().getServer().getScoreboard();
                            if (scoreboard.getTeam(teamName) == null) {
                                ctx.getSource().sendError(Text.literal("Team '" + teamName + "' does not exist."));
                                return 0;
                            }
                            int applied = 0;
                            for (ServerPlayerEntity bot : BotManager.all()) {
                                if (bot != null && bot.isAlive()
                                    && scoreboard.getScoreHolderTeam(bot.getName().getString()) == scoreboard.getTeam(teamName)
                                    && com.jerinex.bot.bot.BotKitManager.give(kitName, bot, ctx.getSource().getServer())) {
                                    applied++;
                                }
                            }
                            int count = applied;
                            ctx.getSource().sendFeedback(() -> Text.literal("Gave kit '" + kitName
                                + "' to " + count + " bot(s) in team '" + teamName + "'."), false);
                            return count;
                        }))))
            .then(literal("spawn").then(argument("team", StringArgumentType.word())
                .suggests((ctx, b) -> { ctx.getSource().getServer().getScoreboard().getTeamNames().forEach(b::suggest); return b.buildFuture(); })
                .then(literal("all").executes(ctx -> spawnTeam(ctx.getSource(),
                    StringArgumentType.getString(ctx, "team"), Integer.MAX_VALUE)))
                .then(argument("count", IntegerArgumentType.integer(1))
                    .executes(ctx -> spawnTeam(ctx.getSource(),
                        StringArgumentType.getString(ctx, "team"), IntegerArgumentType.getInteger(ctx, "count"))))))
            .then(literal("follow").then(argument("team", StringArgumentType.word())
                .suggests((ctx, b) -> { ctx.getSource().getServer().getScoreboard().getTeamNames().forEach(b::suggest); return b.buildFuture(); })
                .then(argument("player", StringArgumentType.word())
                    .suggests((ctx, b) -> { ctx.getSource().getServer().getPlayerManager().getPlayerList().forEach(p -> b.suggest(p.getName().getString())); return b.buildFuture(); })
                    .executes(ctx -> {
                        String teamName = safe(StringArgumentType.getString(ctx, "team"));
                        String playerName = safe(StringArgumentType.getString(ctx, "player"));
                        if (!ctx.getSource().getServer().getScoreboard().getTeamNames().contains(teamName)) {
                            ctx.getSource().sendError(Text.literal("Team '" + teamName + "' does not exist."));
                            return 0;
                        }
                        ServerPlayerEntity target = ctx.getSource().getServer().getPlayerManager().getPlayer(playerName);
                        if (target == null) {
                            ctx.getSource().sendError(Text.literal("Player '" + playerName + "' is not online."));
                            return 0;
                        }
                        int count = com.jerinex.bot.bot.TeamFollowController.followTeam(teamName, target);
                        if (count == 0) {
                            ctx.getSource().sendError(Text.literal("No registered bots in team '" + teamName + "' share a team with " + playerName + "."));
                            return 0;
                        }
                        ctx.getSource().sendFeedback(() -> Text.literal(count + " bot(s) in " + teamName + " are now following " + playerName + "."), false);
                        return count;
                    }))))
            .then(literal("unfollow").then(argument("team", StringArgumentType.word())
                .suggests((ctx, b) -> { ctx.getSource().getServer().getScoreboard().getTeamNames().forEach(b::suggest); return b.buildFuture(); })
                .executes(ctx -> {
                    String teamName = safe(StringArgumentType.getString(ctx, "team"));
                    int count = com.jerinex.bot.bot.TeamFollowController.unfollowTeam(teamName);
                    ctx.getSource().sendFeedback(() -> Text.literal("Stopped team follow for " + count + " bot(s) in " + teamName + "."), false);
                    return count;
                })))
        ));
    }

    private static int spawnTeam(ServerCommandSource source, String teamName, int requested) {
        var scoreboard = source.getServer().getScoreboard();
        var team = scoreboard.getTeam(teamName);
        if (team == null) {
            source.sendError(Text.literal("Team '" + teamName + "' does not exist."));
            return 0;
        }
        int spawned = 0;
        int skipped = 0;
        for (String member : team.getPlayerList().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList()) {
            if (spawned >= requested) break;
            if (BotManager.get(member) != null
                || BotManager.pendingNames().stream().anyMatch(name -> name.equalsIgnoreCase(member))
                || source.getServer().getPlayerManager().getPlayer(member) != null) {
                skipped++;
                continue;
            }
            try {
                double angle = spawned * 2.399963229728653;
                double radius = 2.5 + 0.8 * Math.sqrt(spawned);
                var position = source.getPosition().add(Math.cos(angle) * radius, 0.0, Math.sin(angle) * radius);
                BotManager.spawnAt(member, source, "default", position);
                spawned++;
            } catch (Exception exception) {
                skipped++;
            }
        }
        int result = spawned;
        int omitted = skipped;
        source.sendFeedback(() -> Text.literal("Team '" + teamName + "': requested "
            + (requested == Integer.MAX_VALUE ? "all" : requested) + ", spawned " + result
            + " bot(s), skipped " + omitted + " existing/unavailable member(s)."), false);
        return spawned;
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
