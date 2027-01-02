package com.jerinex.bot.bot;

import net.minecraft.server.MinecraftServer;
import net.minecraft.entity.Entity;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import com.jerinex.bot.command.BotSpawnCommands;
import net.minecraft.util.math.Vec3d;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Lightweight audience players. They are ordinary fake players, deliberately not
 * registered with BotManager, so they never run combat AI.
 */
public final class AudienceController {
    private record Viewer(ServerPlayerEntity player, ServerWorld world, Vec3d center,
                          String shape, double radius, float aimSpeed, int jumpDelay,
                          int jumpCooldown) {}
    private static final Map<UUID, Viewer> VIEWERS = new HashMap<>();
    private static final Map<UUID, Long> RECENT_COMBAT = new HashMap<>();
    private static final Map<UUID, Long> LAST_JUMP = new HashMap<>();
    private static final Map<UUID, Long> NEXT_LOOK_TICK = new HashMap<>();
    private static final Map<UUID, Long> NEXT_STEP_TICK = new HashMap<>();
    private static final Map<UUID, Long> STOP_STEP_TICK = new HashMap<>();
    private static final Map<UUID, Long> ACTIVE_FIGHTERS = new HashMap<>();
    private static long tickCounter;

    private AudienceController() {}

    public static int spawn(ServerCommandSource source, String shape, int radius, int count, String kit) {
        if (source.getPlayer() == null) throw new IllegalArgumentException("Run this command as a player.");
        String normalized = shape.toLowerCase(Locale.ROOT);
        if (!Set.of("circle", "square", "scrambled", "random", "irregular").contains(normalized))
            throw new IllegalArgumentException("Shape must be circle, square, scrambled, random, or irregular.");
        if (radius < 3 || radius > 64) throw new IllegalArgumentException("Radius/distance must be 3–64.");
        if (count < 1 || count > 64) throw new IllegalArgumentException("Audience count must be 1–64.");
        if (kit != null && !BotKitManager.exists(kit))
            throw new IllegalArgumentException("Unknown kit: " + kit);

        ServerPlayerEntity caller = source.getPlayer();
        ServerWorld world = (ServerWorld) caller.getEntityWorld();
        Vec3d center = position(caller);
        int spawned = 0;
        for (int i = 0; i < count; i++) {
            double[] offset = position(normalized, radius, i, count);
            Vec3d pos = center.add(offset[0], 0, offset[1]);
            String name = BotSpawnCommands.randomAudienceName(source.getServer());
            String command = String.format(Locale.US,
                "playerspawn %s at %.2f %.2f %.2f facing %.2f %.2f in survival",
                name, pos.x, pos.y, pos.z, caller.getYaw(), caller.getPitch());
            try {
                source.getServer().getCommandManager().getDispatcher().execute(command, source);
                ServerPlayerEntity player = source.getServer().getPlayerManager().getPlayer(name);
                if (player == null || !player.isAlive()) continue;
                if (kit != null && !BotKitManager.give(kit, player, source.getServer())) {
                    source.getServer().getCommandManager().getDispatcher().execute(
                        "player " + name + " kill", source.getServer().getCommandSource());
                    continue;
                }
                float speed = (float) ThreadLocalRandom.current().nextDouble(2.0, 8.5);
                int delay = ThreadLocalRandom.current().nextInt(5, 45);
                VIEWERS.put(player.getUuid(), new Viewer(player, world, center, normalized,
                    radius, speed, delay, ThreadLocalRandom.current().nextInt(12, 35)));
                spawned++;
            } catch (Exception ignored) {
                // Continue spawning the rest; report only confirmed players.
            }
        }
        return spawned;
    }

    private static double[] position(String shape, int radius, int index, int count) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        double angle = (Math.PI * 2.0 * index / Math.max(1, count)) + random.nextDouble(-0.32, 0.32);
        if (shape.equals("circle")) {
            double r = radius * random.nextDouble(0.82, 1.08);
            return new double[]{Math.cos(angle) * r, Math.sin(angle) * r};
        }
        if (shape.equals("square")) {
            double side = radius * 2.0;
            double perimeter = random.nextDouble(side * 4.0);
            double jitter = random.nextDouble(-radius * 0.12, radius * 0.12);
            if (perimeter < side) return new double[]{-radius + perimeter + jitter, -radius + random.nextDouble(-2, 2)};
            if (perimeter < side * 2) return new double[]{radius + random.nextDouble(-2, 2), -radius + (perimeter - side) + jitter};
            if (perimeter < side * 3) return new double[]{radius - (perimeter - side * 2) + jitter, radius + random.nextDouble(-2, 2)};
            return new double[]{-radius + random.nextDouble(-2, 2), radius - (perimeter - side * 3) + jitter};
        }
        // Scrambled/irregular layouts look like a crowd that gathered naturally,
        // rather than a mathematically perfect ring or grid.
        double r = radius * Math.sqrt(random.nextDouble(0.18, 1.0));
        return new double[]{Math.cos(angle) * r + random.nextDouble(-1.8, 1.8),
                            Math.sin(angle) * r + random.nextDouble(-1.8, 1.8)};
    }

    public static void onCombat(ServerPlayerEntity victim, net.minecraft.entity.Entity attacker) {
        if (victim == null || !(attacker instanceof ServerPlayerEntity fighter) || victim == fighter) return;
        if (VIEWERS.containsKey(victim.getUuid()) || VIEWERS.containsKey(fighter.getUuid())) return;
        long now = System.currentTimeMillis();
        ACTIVE_FIGHTERS.put(victim.getUuid(), now);
        ACTIVE_FIGHTERS.put(fighter.getUuid(), now);
        for (Viewer viewer : VIEWERS.values()) {
            if (viewer.world() != victim.getEntityWorld()) continue;
            double limit = viewer.radius() * viewer.radius();
            if (viewer.center().squaredDistanceTo(position(victim)) <= limit
                && viewer.center().squaredDistanceTo(position(fighter)) <= limit) {
                RECENT_COMBAT.put(viewer.player().getUuid(),
                    now + ThreadLocalRandom.current().nextLong(120, 1100));
            }
        }
    }

    public static void tick(MinecraftServer server) {
        long now = System.currentTimeMillis();
        tickCounter++;
        ACTIVE_FIGHTERS.entrySet().removeIf(entry -> now - entry.getValue() > 6000L);
        for (Viewer viewer : List.copyOf(VIEWERS.values())) {
            ServerPlayerEntity spectator = viewer.player();
            ServerPlayerEntity online = server.getPlayerManager().getPlayer(spectator.getName().getString());
            if (online != spectator || !spectator.isAlive()) {
                VIEWERS.remove(spectator.getUuid());
                RECENT_COMBAT.remove(spectator.getUuid());
                LAST_JUMP.remove(spectator.getUuid());
                NEXT_LOOK_TICK.remove(spectator.getUuid());
                NEXT_STEP_TICK.remove(spectator.getUuid());
                STOP_STEP_TICK.remove(spectator.getUuid());
                continue;
            }
            List<ServerPlayerEntity> fighters = server.getPlayerManager().getPlayerList().stream()
                .filter(p -> p != spectator && p.isAlive() && p.getEntityWorld() == viewer.world())
                .filter(p -> !VIEWERS.containsKey(p.getUuid()))
                .filter(p -> ACTIVE_FIGHTERS.containsKey(p.getUuid())
                    && now - ACTIVE_FIGHTERS.get(p.getUuid()) <= 6000L)
                .filter(p -> viewer.center().squaredDistanceTo(position(p)) <=
                    viewer.radius() * viewer.radius())
                .toList();
            // Audience movement is independent of combat detection: viewers should still
            // look alive and shuffle even during quiet moments between exchanges.
            long nextStep = NEXT_STEP_TICK.getOrDefault(spectator.getUuid(), 0L);
            long stopStep = STOP_STEP_TICK.getOrDefault(spectator.getUuid(), 0L);
            if (tickCounter >= stopStep && stopStep > 0L) {
                runPlayerCommand(server, spectator, "stop");
                STOP_STEP_TICK.remove(spectator.getUuid());
                NEXT_STEP_TICK.put(spectator.getUuid(), tickCounter + ThreadLocalRandom.current().nextLong(12, 28));
            } else if (tickCounter >= nextStep && stopStep == 0L) {
                String direction = ThreadLocalRandom.current().nextBoolean() ? "left" : "right";
                runPlayerCommand(server, spectator, "move " + direction);
                STOP_STEP_TICK.put(spectator.getUuid(), tickCounter + ThreadLocalRandom.current().nextLong(5, 11));
            }
            if (fighters.isEmpty()) continue;

            List<ServerPlayerEntity> centered = fighters.stream()
                .sorted(Comparator.comparingDouble(p -> viewer.center().squaredDistanceTo(position(p))))
                .limit(Math.min(3, fighters.size())).toList();
            ServerPlayerEntity target = centered.get(ThreadLocalRandom.current().nextInt(centered.size()));

            long nextLook = NEXT_LOOK_TICK.getOrDefault(spectator.getUuid(), 0L);
            if (tickCounter >= nextLook) {
                runPlayerCommand(server, spectator, "look upon " + target.getName().getString() + " eyes,feet,closest");
                NEXT_LOOK_TICK.put(spectator.getUuid(),
                    tickCounter + ThreadLocalRandom.current().nextLong(2, 5));
            }

            // Back away from either fighter if they crowd the viewer; keep a real gap.
            ServerPlayerEntity tooClose = fighters.stream()
                .filter(p -> spectator.squaredDistanceTo(p) < 4.0)
                .min(Comparator.comparingDouble(p -> spectator.squaredDistanceTo(p))).orElse(null);
            if (tooClose != null) {
                // The viewer is already facing the fight; use the fake-player action
                // pack to walk backward, rather than relying on setVelocity (which
                // the fake-player tick can overwrite).
                runPlayerCommand(server, spectator, "stop");
                runPlayerCommand(server, spectator, "move backward");
                STOP_STEP_TICK.put(spectator.getUuid(), tickCounter + 6L);
            }

            Long combatAt = RECENT_COMBAT.get(spectator.getUuid());
            long lastJump = LAST_JUMP.getOrDefault(spectator.getUuid(), 0L);
            long cooldownMs = viewer.jumpCooldown() * 50L;
            if (combatAt != null && now >= combatAt && now - combatAt < 1700
                && now - lastJump >= cooldownMs && spectator.isOnGround()
                && ThreadLocalRandom.current().nextInt(100) < 18) {
                spectator.setVelocity(spectator.getVelocity().x, 0.42, spectator.getVelocity().z);
                LAST_JUMP.put(spectator.getUuid(), now);
            }
        }
        RECENT_COMBAT.entrySet().removeIf(e -> now - e.getValue() > 2500);
    }

    public static int clear(MinecraftServer server) {
        int removed = 0;
        for (Viewer viewer : List.copyOf(VIEWERS.values())) {
            String name = viewer.player().getName().getString();
            try {
                server.getCommandManager().getDispatcher().execute("player " + name + " kill", server.getCommandSource());
                removed++;
            } catch (Exception ignored) { }
        }
        VIEWERS.clear();
        RECENT_COMBAT.clear();
        LAST_JUMP.clear();
        NEXT_LOOK_TICK.clear();
        NEXT_STEP_TICK.clear();
        STOP_STEP_TICK.clear();
        ACTIVE_FIGHTERS.clear();
        return removed;
    }

    private static void runPlayerCommand(MinecraftServer server, ServerPlayerEntity player, String action) {
        try {
            server.getCommandManager().getDispatcher().execute(
                "player " + player.getName().getString() + " " + action,
                server.getCommandSource());
        } catch (Exception ignored) { }
    }

    private static Vec3d position(Entity entity) {
        return new Vec3d(entity.getX(), entity.getY(), entity.getZ());
    }

    private static float wrapDegrees(float value) {
        value %= 360.0f;
        if (value >= 180.0f) value -= 360.0f;
        if (value < -180.0f) value += 360.0f;
        return value;
    }
    private static float clamp(float value, float min, float max) { return Math.max(min, Math.min(max, value)); }
}
