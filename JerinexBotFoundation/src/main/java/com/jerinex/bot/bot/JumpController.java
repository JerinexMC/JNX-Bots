package com.jerinex.bot.bot;

import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.hit.HitResult;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;
import net.minecraft.world.Heightmap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Spawns coordinated jump squads and releases staged reserves when a bait is hit. */
public final class JumpController {
    private static final Map<String, Ambush> BAIT_OWNERS = new HashMap<>();
    private static final Map<String, UUID> INVIS_PENDING = new HashMap<>();
    private static final Map<String, UUID> TARGET_PENDING = new HashMap<>();
    private static final Map<String, Integer> TEAM_PENDING = new HashMap<>();
    private static final Map<String, UUID> ELYTRA_PENDING = new HashMap<>();
    private static final Map<String, ElytraFlight> ELYTRA_FLIGHTS = new HashMap<>();

    private static final class ElytraFlight {
        final UUID target;
        final ItemStack[] original;
        int ticks;
        int nextRocketTick = 8;
        boolean secondJumpDone;
        boolean glidingStarted;
        final double lateralBias;
        final double weavePhase;
        final double weaveRate;
        final double verticalBias;
        ElytraFlight(UUID target, ItemStack[] original, ServerPlayerEntity bot) {
            this.target = target; this.original = original;
            this.lateralBias = (bot.getRandom().nextDouble() - 0.5) * 1.35;
            this.weavePhase = bot.getRandom().nextDouble() * Math.PI * 2.0;
            this.weaveRate = 0.045 + bot.getRandom().nextDouble() * 0.035;
            this.verticalBias = (bot.getRandom().nextDouble() - 0.5) * 0.28;
        }
    }

    private static final class Ambush {
        final ServerPlayerEntity target;
        final ServerCommandSource source;
        final String kit;
        final String difficulty;
        final List<String> reserves;
        final boolean reserveInvisible;
        boolean releaseRequested;
        int nextReserveIndex;
        Ambush(ServerPlayerEntity target, ServerCommandSource source, String kit, String difficulty,
               List<String> reserves, boolean reserveInvisible) {
            this.target = target; this.source = source; this.kit = kit;
            this.difficulty = difficulty; this.reserves = new ArrayList<>(reserves);
            this.reserveInvisible = reserveInvisible;
        }
    }

    private JumpController() {}

    public static int start(ServerPlayerEntity target, List<String> names, String style,
                            String kit, String difficulty, ServerCommandSource source) {
        if (target == null || names == null || names.isEmpty()) return 0;
        String mode = style == null ? "rush" : style.toLowerCase(Locale.ROOT);
        if (mode.equals("elytra")) return startElytraEvent(target, names, kit, difficulty, source);
        if (!List.of("invis", "spread", "fakeout", "rush", "surround", "pincer",
            "decoy", "waves", "mixed").contains(mode)) return 0;

        int baitCount = switch (mode) {
            // Invis is a full hidden squad: every requested bot must spawn
            // together and receive invisibility, never wait behind a visible bait.
            // Rush/decoy retain their one-bot bait and staged reserve behavior.
            case "rush", "decoy" -> 1;
            case "invis" -> names.size();
            case "spread", "fakeout" -> Math.min(names.size(), Math.max(1, Math.min(4, (names.size() + 3) / 4)));
            case "waves" -> Math.min(names.size(), Math.max(1, (names.size() + 1) / 2));
            default -> names.size();
        };
        boolean staged = baitCount < names.size();
        boolean reserveInvisible = mode.equals("fakeout") || mode.equals("invis") || mode.equals("mixed");
        List<String> reserves = staged ? new ArrayList<>(names.subList(baitCount, names.size())) : List.of();
        int spawned = 0;
        List<String> spawnedBaits = new ArrayList<>();
        for (int i = 0; i < baitCount; i++) {
            boolean invisible = mode.equals("invis") || (mode.equals("fakeout") && false)
                || (mode.equals("mixed") && i % 2 == 0);
            Vec3d desired = positionFor(target, mode, i, names.size());
            BlockPos safe = BlockPos.ofFloored(desired);
            String name = names.get(i);
            try {
                BotManager.spawnAt(name, source, difficulty,
                    new Vec3d(safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5));
                assignJumpTeam(source, name, i);
                BotManager.giveKitWhenRegistered(name, kit.equalsIgnoreCase("random")
                    ? BotKitManager.randomKit() : kit, source.getServer());
                BotAiController.setTarget(name, target);
                TARGET_PENDING.put(name.toLowerCase(Locale.ROOT), target.getUuid());
                spawnedBaits.add(name.toLowerCase(Locale.ROOT));
                if (invisible) INVIS_PENDING.put(name.toLowerCase(Locale.ROOT), target.getUuid());
                spawned++;
            } catch (Exception ignored) { }
        }
        if (staged && spawned > 0) {
            Ambush ambush = new Ambush(target, source, kit, difficulty, reserves, reserveInvisible);
            for (String baitName : spawnedBaits) BAIT_OWNERS.put(baitName, ambush);
        }
        return spawned;
    }

    private static void assignJumpTeam(ServerCommandSource source, String botName, int index) {
        TEAM_PENDING.put(botName.toLowerCase(Locale.ROOT), Math.floorMod(index, 5));
        applyJumpTeam(source.getServer(), botName, Math.floorMod(index, 5));
    }

    private static void applyJumpTeam(MinecraftServer server, String botName, int index) {
        if (BotManager.get(botName) == null) return;
        String teamName = "Jump" + (Math.floorMod(index, 5) + 1);
        try {
            var dispatcher = server.getCommandManager().getDispatcher();
            var serverSource = server.getCommandSource();
            if (server.getScoreboard().getTeam(teamName) == null) {
                dispatcher.execute("team add " + teamName, serverSource);
            }
            dispatcher.execute("team join " + teamName + " " + botName, serverSource);
            TEAM_PENDING.remove(botName.toLowerCase(Locale.ROOT));
        } catch (Exception ignored) {
            // Retry after asynchronous fake-player registration or command conflicts.
        }
    }

    /** Number of not-yet-deployed reserves staged for this target. */
    public static int stagedReserveCount(ServerPlayerEntity target) {
        if (target == null) return 0;
        java.util.Set<Ambush> unique = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        int count = 0;
        for (Ambush ambush : BAIT_OWNERS.values()) {
            if (ambush.target.getUuid().equals(target.getUuid()) && unique.add(ambush)) {
                count += ambush.reserves.size();
            }
        }
        return count;
    }

    /** A real hit on the bait starts a persistent, retryable reserve release. */
    public static void onBotDamaged(ServerPlayerEntity bot, net.minecraft.entity.LivingEntity attacker) {
        if (bot == null || attacker == null) return;
        Ambush ambush = BAIT_OWNERS.get(bot.getName().getString().toLowerCase(Locale.ROOT));
        if (ambush != null && ambush.target.isAlive()) ambush.releaseRequested = true;
    }

    private static void tickAmbushReleases() {
        java.util.Set<Ambush> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (var entry : new HashMap<>(BAIT_OWNERS).entrySet()) {
            Ambush ambush = entry.getValue();
            if (!visited.add(ambush)) continue;
            if (!ambush.target.isAlive()) {
                BAIT_OWNERS.entrySet().removeIf(e -> e.getValue() == ambush);
                continue;
            }
            String baitName = entry.getKey();
            ServerPlayerEntity bait = BotManager.get(baitName);
            boolean baitPending = BotManager.pendingNames().stream().anyMatch(n -> n.equalsIgnoreCase(baitName));
            if (bait == null && !baitPending) ambush.releaseRequested = true;
            else if (bait != null && !bait.isAlive()) ambush.releaseRequested = true;
            if (!ambush.releaseRequested) continue;

            while (!ambush.reserves.isEmpty()) {
                String name = ambush.reserves.get(0);
                if (BotManager.get(name) != null
                    || BotManager.pendingNames().stream().anyMatch(n -> n.equalsIgnoreCase(name))) {
                    ambush.reserves.remove(0);
                    ambush.nextReserveIndex++;
                    continue;
                }
                int index = ambush.nextReserveIndex;
                Vec3d desired = positionFor(ambush.target, "rush", index, Math.max(1, ambush.reserves.size()));
                BlockPos safe = BlockPos.ofFloored(desired);
                try {
                    BotManager.spawnAt(name, ambush.source, ambush.difficulty,
                        new Vec3d(safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5));
                    assignJumpTeam(ambush.source, name, index);
                    BotManager.giveKitWhenRegistered(name, ambush.kit.equalsIgnoreCase("random")
                        ? BotKitManager.randomKit() : ambush.kit, ambush.source.getServer());
                    BotAiController.setTarget(name, ambush.target);
                    TARGET_PENDING.put(name.toLowerCase(Locale.ROOT), ambush.target.getUuid());
                    if (ambush.reserveInvisible) INVIS_PENDING.put(name.toLowerCase(Locale.ROOT), ambush.target.getUuid());
                    ambush.reserves.remove(0);
                    ambush.nextReserveIndex++;
                } catch (Exception ignored) {
                    break; // Do not discard a reserve when HeroBot temporarily rejects the spawn.
                }
            }
            if (ambush.reserves.isEmpty()) BAIT_OWNERS.entrySet().removeIf(e -> e.getValue() == ambush);
        }
    }

    /** Applies invisibility after asynchronous HeroBot registration completes. */
    public static void tick(MinecraftServer server) {
        // Jump teams are assigned after HeroBot finishes registering the fake player.
        for (var entry : new HashMap<>(TEAM_PENDING).entrySet()) {
            applyJumpTeam(server, entry.getKey(), entry.getValue());
        }
        // HeroBot registration can complete after playerspawn returns. Re-apply
        // the jump target once the fake player is actually online and registered.
        var targetIterator = TARGET_PENDING.entrySet().iterator();
        while (targetIterator.hasNext()) {
            var entry = targetIterator.next();
            ServerPlayerEntity bot = BotManager.get(entry.getKey());
            if (bot == null) continue;
            var targetEntity = bot.getEntityWorld().getEntity(entry.getValue());
            if (targetEntity instanceof ServerPlayerEntity target && target.isAlive()) {
                BotAiController.setTarget(bot.getName().getString(), target);
            }
            targetIterator.remove();
        }
        var iterator = INVIS_PENDING.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            ServerPlayerEntity bot = BotManager.get(entry.getKey());
            if (bot == null) continue;
            bot.addStatusEffect(new StatusEffectInstance(StatusEffects.INVISIBILITY, 9600, 0, false, false, true));
            iterator.remove();
        }
        // Initialize Elytra events only after HeroBot registration and deferred kit delivery.
        for (var entry : new HashMap<>(ELYTRA_PENDING).entrySet()) {
            ServerPlayerEntity bot = BotManager.get(entry.getKey());
            if (bot == null) continue;
            var targetEntity = bot.getEntityWorld().getEntity(entry.getValue());
            if (!(targetEntity instanceof ServerPlayerEntity target) || !target.isAlive()) {
                ELYTRA_PENDING.remove(entry.getKey());
                continue;
            }
            ItemStack[] original = new ItemStack[bot.getInventory().size()];
            for (int slot = 0; slot < original.length; slot++) original[slot] = bot.getInventory().getStack(slot).copy();
            // Slot 38 is the chest equipment slot; slot 0 is the temporary rocket hotbar slot.
            bot.getInventory().setStack(38, new ItemStack(Items.ELYTRA));
            bot.getInventory().setStack(0, new ItemStack(Items.FIREWORK_ROCKET, 64));
            bot.getInventory().setSelectedSlot(0);
            bot.getInventory().setSelectedSlot(0);
            bot.getInventory().markDirty();
            bot.playerScreenHandler.sendContentUpdates();
            ELYTRA_FLIGHTS.put(entry.getKey(), new ElytraFlight(target.getUuid(), original, bot));
            ELYTRA_PENDING.remove(entry.getKey());
        }
        tickElytraFlights();
        tickAmbushReleases();
    }

    private static int startElytraEvent(ServerPlayerEntity target, List<String> names, String kit,
                                        String difficulty, ServerCommandSource source) {
        ServerWorld world = (ServerWorld) target.getEntityWorld();
        Vec3d forward = target.getRotationVec(1.0f);
        Vec3d flat = new Vec3d(forward.x, 0.0, forward.z);
        if (flat.lengthSquared() < 1.0E-5) flat = new Vec3d(0.0, 0.0, 1.0);
        flat = flat.normalize();
        int spawned = 0;
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            // Distinct approach lanes and distances create a loose, staggered aerial pull-up.
            // A few bots start much farther out so the squad arrives in separate waves.
            double angle = target.getRandom().nextDouble() * Math.PI * 2.0;
            double radius = i < Math.min(3, names.size())
                ? 112.0 + target.getRandom().nextDouble() * 28.0
                : 220.0 + target.getRandom().nextDouble() * 180.0;
            double height = target.getY() + target.getRandom().nextInt(61) - 18.0;
            Vec3d desired = new Vec3d(target.getX() + Math.cos(angle) * radius,
                height, target.getZ() + Math.sin(angle) * radius);
            BlockPos safe = BlockPos.ofFloored(desired);
            try {
                BotManager.spawnAt(name, source, difficulty,
                    new Vec3d(safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5));
                String chosenKit = kit.equalsIgnoreCase("random") ? BotKitManager.randomKit() : kit;
                BotManager.giveKitWhenRegistered(name, chosenKit, source.getServer());
                BotAiController.setTarget(name, target);
                TARGET_PENDING.put(name.toLowerCase(Locale.ROOT), target.getUuid());
                ELYTRA_PENDING.put(name.toLowerCase(Locale.ROOT), target.getUuid());
                spawned++;
            } catch (Exception ignored) { }
        }
        return spawned;
    }

    /** True while the event owns this bot; ordinary combat must not overwrite flight velocity. */
    public static boolean isElytraActive(ServerPlayerEntity bot) {
        return bot != null && ELYTRA_FLIGHTS.containsKey(bot.getName().getString().toLowerCase(Locale.ROOT));
    }

    private static void tickElytraFlights() {
        for (var entry : new HashMap<>(ELYTRA_FLIGHTS).entrySet()) {
            ServerPlayerEntity bot = BotManager.get(entry.getKey());
            ElytraFlight flight = entry.getValue();
            if (bot == null || !bot.isAlive()) {
                ELYTRA_FLIGHTS.remove(entry.getKey());
                continue;
            }
            var targetEntity = bot.getEntityWorld().getEntity(flight.target);
            if (!(targetEntity instanceof ServerPlayerEntity target) || !target.isAlive()) {
                restoreElytraInventory(bot, flight);
                ELYTRA_FLIGHTS.remove(entry.getKey());
                continue;
            }
            flight.ticks++;
            double distance = Math.sqrt(bot.squaredDistanceTo(target));
            if (distance <= 20.0) {
                restoreElytraInventory(bot, flight);
                ELYTRA_FLIGHTS.remove(entry.getKey());
                BotAiController.setTarget(bot.getName().getString(), target);
                continue;
            }

            if (flight.ticks == 1 && bot.isOnGround()) {
                bot.setPitch(-12.0f);
                bot.jump();
            }
            if (flight.ticks == 4 && !flight.secondJumpDone) {
                // Preserve the requested event double-jump pulse; Elytra activation
                // is retried below once the bot is actually falling (vanilla requirement).
                bot.jump();
                flight.secondJumpDone = true;
            }
            if (!flight.secondJumpDone) continue;

            if (!bot.isOnGround() && !bot.isGliding() && bot.getVelocity().y <= 0.02) {
                bot.startGliding();
                flight.glidingStarted = bot.isGliding();
            }
            if (!bot.isGliding()) {
                // Do not let a failed early startGliding call end the event. Keep
                // the bot airborne and retry every tick as soon as it can glide.
                bot.setPitch(-18.0f);
                bot.setSprinting(true);
                Vec3d launch = bot.getRotationVec(1.0f);
                bot.setVelocity(launch.x * 0.28, Math.max(bot.getVelocity().y, -0.03), launch.z * 0.28);
                continue;
            }

            Vec3d toTarget = new Vec3d(target.getX() - bot.getX(),
                target.getY() + 1.0 - bot.getY(), target.getZ() - bot.getZ());
            if (toTarget.lengthSquared() < 1.0E-5) continue;
            Vec3d direct = toTarget.normalize();
            Vec3d side = new Vec3d(-direct.z, 0.0, direct.x);
            double weave = Math.sin(flight.ticks * flight.weaveRate + flight.weavePhase);
            // Keep a loose Avengers-style approach: each bot has its own lane,
            // gentle vertical offset and weave instead of stacking on one line.
            Vec3d desired = direct.add(side.multiply(flight.lateralBias + weave * 0.42))
                .add(0.0, flight.verticalBias + Math.cos(flight.ticks * flight.weaveRate * 0.7 + flight.weavePhase) * 0.12, 0.0)
                .normalize();
            Vec3d safe = chooseFlightDirection(bot, desired);
            if (safe == null) {
                // Climb gently when every horizontal lane is obstructed.
                bot.setVelocity(bot.getVelocity().x * 0.45, 0.24, bot.getVelocity().z * 0.45);
                bot.setPitch(-18.0f);
            } else {
                bot.setYaw((float)(Math.toDegrees(Math.atan2(-safe.x, safe.z))));
                bot.setHeadYaw(bot.getYaw());
                bot.setPitch((float)-Math.toDegrees(Math.atan2(safe.y,
                    Math.sqrt(safe.x * safe.x + safe.z * safe.z))));
                bot.setVelocity(safe.x * 1.05, Math.max(-0.18, Math.min(0.22, safe.y * 0.45)),
                    safe.z * 1.05);
            }
            if (flight.ticks >= flight.nextRocketTick) {
                bot.getInventory().setSelectedSlot(0);
                bot.interactionManager.interactItem(bot, bot.getEntityWorld(),
                    bot.getMainHandStack(), Hand.MAIN_HAND);
                flight.nextRocketTick = flight.ticks + 24 + bot.getRandom().nextInt(25);
            }
        }
    }

    private static Vec3d chooseFlightDirection(ServerPlayerEntity bot, Vec3d desired) {
        Vec3d side = new Vec3d(-desired.z, 0.0, desired.x);
        Vec3d[] candidates = { desired, desired.add(side.multiply(0.65)).normalize(),
            desired.subtract(side.multiply(0.65)).normalize(),
            desired.add(0.0, 0.45, 0.0).normalize() };
        for (Vec3d candidate : candidates) {
            if (clearFlightLane(bot, candidate, 1.5) && clearFlightLane(bot, candidate, 3.0)) return candidate;
        }
        return null;
    }

    private static boolean clearFlightLane(ServerPlayerEntity bot, Vec3d direction, double distance) {
        var world = bot.getEntityWorld();
        double x = bot.getX() + direction.x * distance;
        double y = bot.getY() + direction.y * distance;
        double z = bot.getZ() + direction.z * distance;
        BlockPos feet = BlockPos.ofFloored(x, y, z);
        for (int dx = -1; dx <= 1; dx++) for (int dy = 0; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
            BlockPos pos = feet.add(dx, dy, dz);
            if (!world.getBlockState(pos).getCollisionShape(world, pos).isEmpty()) return false;
        }
        return true;
    }

    private static void restoreElytraInventory(ServerPlayerEntity bot, ElytraFlight flight) {
        var inventory = bot.getInventory();
        for (int slot = 0; slot < Math.min(inventory.size(), flight.original.length); slot++) {
            inventory.setStack(slot, flight.original[slot].copy());
        }
        inventory.markDirty();
        bot.playerScreenHandler.sendContentUpdates();
        bot.stopGliding();
    }

    private static Vec3d positionFor(ServerPlayerEntity target, String style, int index, int count) {
        Vec3d targetPosition = new Vec3d(target.getX(), target.getY(), target.getZ());
        Vec3d forward = target.getRotationVec(1.0f);
        Vec3d flat = new Vec3d(forward.x, 0.0, forward.z);
        if (flat.lengthSquared() < 1.0E-5) flat = new Vec3d(0, 0, 1);
        flat = flat.normalize();
        Vec3d side = new Vec3d(-flat.z, 0, flat.x);
        double angle = (Math.PI * 2.0 * index / Math.max(1, count));
        return switch (style) {
            case "rush" -> targetPosition.add(flat.multiply(12.0 + index * 1.5)).add(side.multiply((index % 3 - 1) * 2.0));
            case "surround" -> targetPosition.add(Math.cos(angle) * 9.0, 0, Math.sin(angle) * 9.0);
            case "pincer" -> targetPosition.subtract(flat.multiply(13.0)).add(side.multiply(index % 2 == 0 ? 7.0 : -7.0));
            case "spread", "fakeout", "decoy", "waves", "mixed", "invis" ->
                targetPosition.subtract(flat.multiply(28.0)).add(side.multiply((index - (count - 1) / 2.0) * 5.0));
            default -> targetPosition.add(flat.multiply(10.0));
        };
    }

    private static BlockPos safeFeet(ServerWorld world, Vec3d desired, int baseY,
                                     ServerPlayerEntity observer, boolean requireCover) {
        BlockPos origin = BlockPos.ofFloored(desired);
        for (int radius = 0; radius <= 5; radius++) {
            for (int dy = 6; dy >= -8; dy--) {
                for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                    if (radius > 0 && Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    BlockPos feet = origin.add(dx, dy, dz);
                    var floor = world.getBlockState(feet.down());
                    if (!world.getBlockState(feet).isAir() || !world.getBlockState(feet.up()).isAir()) continue;
                    if (!world.getFluidState(feet).isEmpty() || !world.getFluidState(feet.up()).isEmpty()) continue;
                    if (floor.getCollisionShape(world, feet.down()).isEmpty()) continue;
                    if (feet.getY() < world.getBottomY() + 1 || feet.getY() > world.getTopY(Heightmap.Type.WORLD_SURFACE, feet.getX(), feet.getZ())) continue;
                    if (requireCover) {
                        Vec3d from = observer.getEyePos();
                        Vec3d to = Vec3d.ofCenter(feet).add(0.0, 0.8, 0.0);
                        var hit = world.raycast(new RaycastContext(from, to,
                            RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, observer));
                        if (hit.getType() != HitResult.Type.BLOCK) continue;
                    }
                    return feet;
                }
            }
        }
        return null;
    }
}
