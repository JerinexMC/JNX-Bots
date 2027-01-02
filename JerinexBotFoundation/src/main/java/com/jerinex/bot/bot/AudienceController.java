package com.jerinex.bot.bot;

import net.minecraft.server.MinecraftServer;
import net.minecraft.entity.Entity;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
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
    private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";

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
            String name = uniqueName(source.getServer());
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

    private static String uniqueName(MinecraftServer server) {
        for (int attempt = 0; attempt < 100; attempt++) {
            StringBuilder name = new StringBuilder("JNXView");
            for (int i = 0; i < 5; i++) name.append(ALPHABET.charAt(ThreadLocalRandom.current().nextInt(ALPHABET.length())));
            if (server.getPlayerManager().getPlayer(name.toString()) == null) return name.toString();
        }
        throw new IllegalStateException("Could not find an available audience player name.");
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
        if (victim == null || attacker == null) return;
        long now = System.currentTimeMillis();
        for (Viewer viewer : VIEWERS.values()) {
            if (viewer.world() != victim.getEntityWorld()) continue;
            if (viewer.center().squaredDistanceTo(position(victim)) <= (viewer.radius() + 5) * (viewer.radius() + 5))
                RECENT_COMBAT.put(viewer.player().getUuid(), now + ThreadLocalRandom.current().nextLong(120, 1100));
        }
    }

    public static void tick(MinecraftServer server) {
        long now = System.currentTimeMillis();
        for (Viewer viewer : List.copyOf(VIEWERS.values())) {
            ServerPlayerEntity spectator = viewer.player();
            ServerPlayerEntity online = server.getPlayerManager().getPlayer(spectator.getName().getString());
            if (online != spectator || !spectator.isAlive()) {
                VIEWERS.remove(spectator.getUuid());
                RECENT_COMBAT.remove(spectator.getUuid());
                LAST_JUMP.remove(spectator.getUuid());
                continue;
            }
            List<ServerPlayerEntity> fighters = server.getPlayerManager().getPlayerList().stream()
                .filter(p -> p != spectator && p.isAlive() && p.getEntityWorld() == viewer.world())
                .filter(p -> !VIEWERS.containsKey(p.getUuid()))
                .filter(p -> viewer.center().squaredDistanceTo(position(p)) <=
                    (viewer.radius() + 5) * (viewer.radius() + 5))
                .toList();
            if (fighters.isEmpty()) continue;
            ServerPlayerEntity target = fighters.stream()
                .min(Comparator.comparingDouble(p -> spectator.squaredDistanceTo(p))).orElse(null);
            if (target == null) continue;

            Vec3d delta = position(target).add(0, 1.45, 0)
                .subtract(position(spectator).add(0, 1.62, 0));
            double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
            float targetYaw = (float) (Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90.0);
            float targetPitch = (float) -Math.toDegrees(Math.atan2(delta.y, Math.max(0.001, horizontal)));
            float yawDiff = wrapDegrees(targetYaw - spectator.getYaw());
            float pitchDiff = targetPitch - spectator.getPitch();
            float maxTurn = viewer.aimSpeed();
            spectator.setYaw(spectator.getYaw() + clamp(yawDiff, -maxTurn, maxTurn));
            spectator.setHeadYaw(spectator.getYaw());
            spectator.setBodyYaw(spectator.getYaw());
            spectator.setPitch(spectator.getPitch() + clamp(pitchDiff, -maxTurn * 0.7f, maxTurn * 0.7f));

            // Back away from either fighter if they crowd the viewer; keep a real gap.
            ServerPlayerEntity tooClose = fighters.stream()
                .filter(p -> spectator.squaredDistanceTo(p) < 4.0)
                .min(Comparator.comparingDouble(p -> spectator.squaredDistanceTo(p))).orElse(null);
            if (tooClose != null) {
                Vec3d away = position(spectator).subtract(position(tooClose)).normalize();
                spectator.setVelocity(away.x * 0.19, spectator.getVelocity().y, away.z * 0.19);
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
        return removed;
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
