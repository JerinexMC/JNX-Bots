package com.jerinex.bot.bot;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import com.jerinex.bot.mixin.ServerPlayerEntityAccessor;
import net.minecraft.network.packet.s2c.play.PlayerListS2CPacket;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.Vec2f;
import net.minecraft.util.math.Vec3d;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class BotManager {
    private static final Map<String, ServerPlayerEntity> BOTS = new ConcurrentHashMap<>();
    private static final Map<String, String> DIFFICULTIES = new ConcurrentHashMap<>();
    private static final Map<String, String> PENDING_KITS = new ConcurrentHashMap<>();
    private static final java.util.Set<String> SKIN_ATTEMPTED = ConcurrentHashMap.newKeySet();
    private record PendingSpawn(String name, int ticksRemaining) {}
    private static final Map<String, PendingSpawn> PENDING = new ConcurrentHashMap<>();
    private static final int SPAWN_REGISTRATION_TIMEOUT_TICKS = 200;
    private static final int FAKE_TAB_REFRESH_INTERVAL_TICKS = 100;
    private static final Map<UUID, Integer> FAKE_TAB_LATENCIES = new ConcurrentHashMap<>();
    private static long fakeTabRefreshTicks;
    private static int randomPing() { return ThreadLocalRandom.current().nextInt(21, 59); }
    private static int randomPing(int current) { return Math.max(21, Math.min(58, current + ThreadLocalRandom.current().nextInt(-1, 2))); }

    private BotManager() {}

    /**
     * Spawn through HeroBot's playerspawn command.
     *
     * This intentionally follows the working approach used by the old
     * JerinexPvPAI BotManager instead of constructing a FakePlayer directly.
     */
    public static ServerPlayerEntity spawn(String name, ServerCommandSource source) throws Exception {
        return spawn(name, source, "default");
    }

    public static ServerPlayerEntity spawn(String name, ServerCommandSource source, String difficulty) throws Exception {
        Vec3d defaultPosition = source.getPosition().add(1.5, 0.0, 1.5);
        return spawnAt(name, source, difficulty, defaultPosition);
    }

    /** Spawn at an explicit, pre-validated feet position. */
    public static ServerPlayerEntity spawnAt(String name, ServerCommandSource source, String difficulty, Vec3d spawnPosition) throws Exception {
        String key = normalize(name);
        String normalizedDifficulty = difficulty == null ? "default" : difficulty.toLowerCase(Locale.ROOT);
        if (normalizedDifficulty.equals("normal")) normalizedDifficulty = "easy";
        if (!java.util.Set.of("default", "easy", "normal", "medium", "hard", "smart", "nn").contains(normalizedDifficulty)) {
            throw new IllegalArgumentException("Difficulty must be easy, medium, hard, smart, or default.");
        }
        if (BOTS.containsKey(key) || PENDING.containsKey(key)) {
            throw new IllegalArgumentException("A JNX bot with that name is already registered.");
        }

        ServerPlayerEntity existing = source.getServer().getPlayerManager().getPlayer(name);
        if (existing != null) {
            throw new IllegalArgumentException("A player or bot named " + name + " is already online.");
        }

        Vec3d pos = spawnPosition;
        Vec2f rotation = source.getRotation();

        // Place the bot slightly beside the command source, using the same
        // HeroBot command path used by the old JerinexPvPAI implementation.
        String command = String.format(
            Locale.US,
            "playerspawn %s at %.2f %.2f %.2f facing %.2f %.2f in survival",
            name,
            pos.x,
            pos.y,
            pos.z,
            rotation.y,
            rotation.x
        );

        source.getServer().getCommandManager().getDispatcher().execute(command, source);

        // Do not report success just because the command executed: confirm
        // that the server's player manager now contains the spawned player.
        ServerPlayerEntity bot = source.getServer().getPlayerManager().getPlayer(name);
        if (bot != null && bot.isAlive()) {
            BOTS.put(key, bot);
            FAKE_TAB_LATENCIES.put(bot.getUuid(), randomPing());
            DIFFICULTIES.put(key, normalizedDifficulty);
            return bot;
        }

        // HeroBot can finish adding the player after its command returns.
        // Keep the spawn pending and let the server tick register it once online.
        PENDING.put(key, new PendingSpawn(name, SPAWN_REGISTRATION_TIMEOUT_TICKS));
        DIFFICULTIES.put(key, normalizedDifficulty);
        return null;
    }

    public static ServerPlayerEntity remove(String name) {
        String key = normalize(name);
        PENDING.remove(key);
        PENDING_KITS.remove(key);
        DIFFICULTIES.remove(key);
        com.jerinex.bot.bot.BotAiController.removeState(name);
        ServerPlayerEntity bot = BOTS.remove(normalize(name));
        if (bot == null) return null;
        FAKE_TAB_LATENCIES.remove(bot.getUuid());

        try {
            ServerWorld world = (ServerWorld) bot.getEntityWorld();
            String botName = bot.getName().getString();
            world.getServer().getCommandManager().getDispatcher().execute(
                "player " + botName + " kill",
                world.getServer().getCommandSource()
            );
        } catch (Exception exception) {
            BOTS.put(normalize(name), bot);
            throw new IllegalStateException("Could not remove bot " + name + ": " + exception.getMessage(), exception);
        }
        return bot;
    }

    /** Manually adopt an already-online HeroBot player into the JNX registry. */
    public static ServerPlayerEntity registerExisting(String name, MinecraftServer server) {
        ServerPlayerEntity player = server.getPlayerManager().getPlayer(name);
        if (player == null || !player.isAlive()) return null;
        String key = normalize(name);
        PENDING.remove(key);
        BOTS.put(key, player);
        FAKE_TAB_LATENCIES.put(player.getUuid(), randomPing());
        applySkin(player, server);
        refreshFakeTabLatencies(server, true);
        return player;
    }

    public static ServerPlayerEntity get(String name) {
        return BOTS.get(normalize(name));
    }

    /** Apply a kit now, or defer it until HeroBot finishes registering the spawned player. */
    public static boolean giveKitWhenRegistered(String name, String kit, MinecraftServer server) {
        ServerPlayerEntity bot = get(name);
        if (bot != null) return BotKitManager.give(kit, bot, server);
        if (PENDING.containsKey(normalize(name))) {
            PENDING_KITS.put(normalize(name), kit);
            return true;
        }
        return false;
    }

    public static String difficulty(String name) {
        return DIFFICULTIES.getOrDefault(normalize(name), "default");
    }

    public static boolean setDifficulty(String name, String difficulty) {
        String key = normalize(name);
        if (!BOTS.containsKey(key)) return false;
        String value = difficulty == null ? "" : difficulty.toLowerCase(Locale.ROOT);
        if (value.equals("normal")) value = "easy";
        if (!java.util.Set.of("default", "easy", "medium", "hard", "smart", "nn").contains(value)) return false;
        DIFFICULTIES.put(key, value);
        com.jerinex.bot.bot.BotAiController.resetBotState(name);
        return true;
    }

    public static Collection<ServerPlayerEntity> all() {
        return java.util.List.copyOf(BOTS.values());
    }

    public static Collection<String> pendingNames() {
        return PENDING.values().stream().map(PendingSpawn::name).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    /** Register HeroBot players once they appear in the server player manager. */
    public static void tick(MinecraftServer server) {
        // Remove stale registry entries when HeroBot/player management has removed the fake player.
        for (Map.Entry<String, ServerPlayerEntity> entry : java.util.List.copyOf(BOTS.entrySet())) {
            String key = entry.getKey();
            ServerPlayerEntity registered = entry.getValue();
            ServerPlayerEntity online = server.getPlayerManager().getPlayer(registered.getName().getString());
            if (online != registered) {
                BOTS.remove(key, registered);
                FAKE_TAB_LATENCIES.remove(registered.getUuid());
                DIFFICULTIES.remove(key);
                SKIN_ATTEMPTED.remove(key);
                BotAiController.removeState(registered.getName().getString());
            } else if (!registered.isAlive()) {
                // Remove only this fake player's membership. Preserve the scoreboard
                // team itself and every real player's membership in player-created teams.
                try {
                    var scoreboard = server.getScoreboard();
                    var currentTeam = scoreboard.getScoreHolderTeam(registered.getName().getString());
                    // Only detach a dead JNX bot from the two teams owned by the
                    // built-in bot battle setup. Never alter player-created teams.
                    if (currentTeam != null && ("TeamPlayer".equals(currentTeam.getName())
                        || "TeamBot".equals(currentTeam.getName()))) {
                        server.getCommandManager().getDispatcher().execute(
                            "team leave " + registered.getName().getString(), server.getCommandSource());
                    }
                } catch (Exception ignored) { }
                BotAiController.removeState(registered.getName().getString());
            }
        }
        for (Map.Entry<String, PendingSpawn> entry : java.util.List.copyOf(PENDING.entrySet())) {
            String key = entry.getKey();
            PendingSpawn pending = entry.getValue();
            ServerPlayerEntity player = server.getPlayerManager().getPlayer(pending.name());
            if (player != null && player.isAlive()) {
                BOTS.put(key, player);
                FAKE_TAB_LATENCIES.put(player.getUuid(), randomPing());
                DIFFICULTIES.putIfAbsent(key, "default");
                applySkin(player, server);
                PENDING.remove(key);
                String pendingKit = PENDING_KITS.remove(key);
                if (pendingKit != null) BotKitManager.give(pendingKit, player, server);
                refreshFakeTabLatencies(server, true);
                continue;
            }

            int remaining = pending.ticksRemaining() - 1;
            if (remaining <= 0) {
                PENDING.remove(key, pending);
                PENDING_KITS.remove(key);
            } else {
                PENDING.replace(key, pending, new PendingSpawn(pending.name(), remaining));
            }
        }
        refreshFakeTabLatencies(server, false);
    }

    /** Returns the client-visible fake TAB latency for a registered bot, or null when disabled. */
    public static Integer fakeTabLatency(UUID playerId) {
        return FAKE_TAB_LATENCIES.get(playerId);
    }

    /** Give every registered bot an independent cosmetic TAB ping from 21–58 ms. */
    private static void refreshFakeTabLatencies(MinecraftServer server, boolean force) {
        fakeTabRefreshTicks++;
        boolean missingBot = BOTS.values().stream().anyMatch(bot -> !FAKE_TAB_LATENCIES.containsKey(bot.getUuid()));
        if (!force && !missingBot && fakeTabRefreshTicks % FAKE_TAB_REFRESH_INTERVAL_TICKS != 0) return;
        java.util.List<ServerPlayerEntity> viewers = server.getPlayerManager().getPlayerList().stream()
            .filter(player -> get(player.getName().getString()) == null).toList();
        for (ServerPlayerEntity bot : BOTS.values()) {
            if (!bot.isAlive()) continue;
            int previousLatency = FAKE_TAB_LATENCIES.getOrDefault(bot.getUuid(), 48);
            int displayedLatency = randomPing(previousLatency);
            FAKE_TAB_LATENCIES.put(bot.getUuid(), displayedLatency);
            PlayerListS2CPacket packet = new PlayerListS2CPacket(PlayerListS2CPacket.Action.UPDATE_LATENCY, bot);
            for (ServerPlayerEntity viewer : viewers) networkHandler(viewer).sendPacket(packet);
        }
    }

    private static ServerPlayNetworkHandler networkHandler(ServerPlayerEntity player) {
        return ((ServerPlayerEntityAccessor) (Object) player).jerinexbot$getNetworkHandler();
    }

    private static void applySkin(ServerPlayerEntity bot, MinecraftServer server) {
        String name = bot.getName().getString();
        String key = normalize(name);
        if (!SKIN_ATTEMPTED.add(key)) return;
        try {
            server.getCommandManager().getDispatcher().execute(
                "skin set mojang " + name + " " + name,
                server.getCommandSource()
            );
        } catch (Exception exception) {
            // Skin provider/plugin may not be ready on the same tick as player registration.
            SKIN_ATTEMPTED.remove(key);
        }
    }

    public static void removeAll() {
        for (String name : java.util.List.copyOf(BOTS.keySet())) {
            try {
                remove(name);
            } catch (Exception ignored) {
                // Server shutdown must continue even if a bot cannot be removed.
            }
        }
        BOTS.clear();
        PENDING.clear();
        PENDING_KITS.clear();
        DIFFICULTIES.clear();
        SKIN_ATTEMPTED.clear();
        FAKE_TAB_LATENCIES.clear();
    }

    private static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
