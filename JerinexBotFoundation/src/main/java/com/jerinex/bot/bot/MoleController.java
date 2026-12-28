package com.jerinex.bot.bot;

import net.minecraft.block.BlockState;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dedicated low-technique combat mode for close-quarters cave fights.
 * While active this controller owns movement and attacks, preventing the
 * ordinary PvP controller and its movement techniques from running.
 */
public final class MoleController {
    private static final Map<String, State> STATES = new ConcurrentHashMap<>();
    private static final double ACTIVATION_RANGE = 4.0;
    private static final double ATTACK_RANGE = 3.0;

    private static final class State {
        boolean active;
        long closeRangeSince = -1L;
        long nextJumpTick;
        boolean critJumpPending;
    }

    private MoleController() {}

    public static void resetAll() {
        STATES.clear();
    }

    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (!com.jerinex.bot.config.BotConfig.get().moleEnabled) {
            STATES.remove(key(bot));
            return false;
        }

        String id = key(bot);
        State state = STATES.computeIfAbsent(id, ignored -> new State());
        World world = bot.getEntityWorld();

        if (!state.active) {
            if (target == null || !target.isAlive()
                || bot.squaredDistanceTo(target) > ACTIVATION_RANGE * ACTIVATION_RANGE
                || !bot.canSee(target)
                || !bot.isOnGround()
                || !touchingWall(bot, world)
                || !touchingCaveBlock(bot, world)) {
                return false;
            }
            state.active = true;
            state.closeRangeSince = -1L;
            state.nextJumpTick = tick;
        }

        // Surface contact ends Mole mode. Dirt and gravel are deliberately
        // ignored so ordinary dirt/gravel cave transitions do not cancel it.
        if (touchingSurfaceBlock(bot, world)) {
            STATES.remove(id);
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setSprinting(false);
            bot.setSneaking(false);
            return false;
        }

        if (target == null || !target.isAlive()) {
            halt(bot);
            return true;
        }

        double distance = Math.sqrt(bot.squaredDistanceTo(target));
        boolean visible = distance <= ACTIVATION_RANGE && bot.canSee(target);
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        face(bot, target);

        if (!visible) {
            haltHorizontal(bot);
            return true;
        }

        if (distance <= 2.0) {
            if (state.closeRangeSince < 0L) state.closeRangeSince = tick;
        } else {
            state.closeRangeSince = -1L;
        }

        // Mole movement is deliberately simple: back away without strafing.
        // Once the opponent has stayed within two blocks for two seconds,
        // accept the close-range engagement instead of endlessly retreating.
        boolean acceptCloseRange = state.closeRangeSince >= 0L
            && tick - state.closeRangeSince >= 40L;
        if (!acceptCloseRange && distance > 1.65) {
            Vec3d away = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
            if (away.lengthSquared() > 0.0001) {
                away = away.normalize().multiply(0.12);
                bot.setVelocity(away.x, bot.getVelocity().y, away.z);
            }
        } else {
            haltHorizontal(bot);
        }

        // If the opponent stands on a pressure plate while below the bot,
        // Mole mode always sneaks.
        BlockPos targetFeet = target.getBlockPos();
        String blockBelowTarget = Registries.BLOCK.getId(world.getBlockState(targetFeet.down()).getBlock()).getPath();
        bot.setSneaking(target.getY() > bot.getY() && blockBelowTarget.endsWith("pressure_plate"));

        if (distance > ATTACK_RANGE || !bot.canSee(target) || blockedByWebOrLever(bot, target, world)) {
            return true;
        }

        boolean targetHeadWebbed = world.getBlockState(targetFeet.up()).isOf(Items.COBWEB.getBlock());
        boolean noCobwebAboveBot = !hasCobwebAbove(bot, world);
        boolean critAllowed = targetHeadWebbed || noCobwebAboveBot;
        float cooldown = bot.getAttackCooldownProgress(0.5f);

        if (state.critJumpPending) {
            if (!bot.isOnGround() && bot.fallDistance > 0.0f && cooldown >= 0.90f
                && !bot.isSprinting() && bot.canSee(target)) {
                attack(bot, target);
                state.critJumpPending = false;
                state.nextJumpTick = tick + 3L;
            } else if (bot.isOnGround() && tick > state.nextJumpTick + 8L) {
                state.critJumpPending = false;
            }
            return true;
        }

        if (cooldown >= 0.90f) {
            if (critAllowed && bot.isOnGround() && tick >= state.nextJumpTick) {
                bot.jump();
                state.critJumpPending = true;
                state.nextJumpTick = tick + 3L;
            } else if (bot.isOnGround()) {
                // No jump is performed when the Mole crit conditions are false.
                attack(bot, target);
            } else if (bot.fallDistance > 0.0f && critAllowed && !bot.isSprinting()) {
                attack(bot, target);
            }
        }
        return true;
    }

    private static void attack(ServerPlayerEntity bot, LivingEntity target) {
        bot.attack(target);
        bot.swingHand(Hand.MAIN_HAND);
    }

    private static void face(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d delta = target.getEyePos().subtract(bot.getEyePos());
        double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        float yaw = (float) (Math.atan2(delta.z, delta.x) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) -(Math.atan2(delta.y, horizontal) * 180.0 / Math.PI);
        bot.setYaw(yaw);
        bot.setHeadYaw(yaw);
        bot.setPitch(pitch);
    }

    private static boolean hasCobwebAbove(ServerPlayerEntity bot, World world) {
        BlockPos feet = bot.getBlockPos();
        for (int y = 1; y <= 3; y++) {
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    if (world.getBlockState(feet.add(x, y, z)).isOf(Items.COBWEB.getBlock())) return true;
                }
            }
        }
        return false;
    }

    private static boolean blockedByWebOrLever(ServerPlayerEntity bot, LivingEntity target, World world) {
        // canSee() performs the vanilla block-visibility test. A cobweb or
        // lever in the line of sight therefore prevents an attack through it.
        return !bot.canSee(target);
    }

    private static boolean touchingWall(ServerPlayerEntity bot, World world) {
        Box body = bot.getBoundingBox();
        Box touch = body.expand(0.06, 0.0, 0.06);
        int minX = BlockPos.ofFloored(touch.minX).getX();
        int maxX = BlockPos.ofFloored(touch.maxX).getX();
        int minY = BlockPos.ofFloored(body.minY + 0.05).getY();
        int maxY = BlockPos.ofFloored(body.maxY - 0.05).getY();
        int minZ = BlockPos.ofFloored(touch.minZ).getZ();
        int maxZ = BlockPos.ofFloored(touch.maxZ).getZ();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (intersectsCollision(world, pos, touch)) {
                        double dx = Math.abs((x + 0.5) - bot.getX());
                        double dz = Math.abs((z + 0.5) - bot.getZ());
                        if (dx > 0.30 || dz > 0.30) return true;
                    }
                }
            }
        }
        return bot.horizontalCollision;
    }

    private static boolean touchingCaveBlock(ServerPlayerEntity bot, World world) {
        Box touch = bot.getBoundingBox().expand(0.06, 0.04, 0.06);
        int minX = BlockPos.ofFloored(touch.minX).getX();
        int maxX = BlockPos.ofFloored(touch.maxX).getX();
        int minY = BlockPos.ofFloored(touch.minY - 0.08).getY();
        int maxY = BlockPos.ofFloored(touch.maxY).getY();
        int minZ = BlockPos.ofFloored(touch.minZ).getZ();
        int maxZ = BlockPos.ofFloored(touch.maxZ).getZ();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (isCaveBlock(world.getBlockState(pos)) && intersectsCollision(world, pos, touch)) return true;
                }
            }
        }
        return false;
    }

    private static boolean touchingSurfaceBlock(ServerPlayerEntity bot, World world) {
        Box touch = bot.getBoundingBox().expand(0.06, 0.04, 0.06);
        int minX = BlockPos.ofFloored(touch.minX).getX();
        int maxX = BlockPos.ofFloored(touch.maxX).getX();
        int minY = BlockPos.ofFloored(touch.minY - 0.08).getY();
        int maxY = BlockPos.ofFloored(touch.maxY).getY();
        int minZ = BlockPos.ofFloored(touch.minZ).getZ();
        int maxZ = BlockPos.ofFloored(touch.maxZ).getZ();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState state = world.getBlockState(pos);
                    String path = Registries.BLOCK.getId(state.getBlock()).getPath();
                    if (!path.equals("dirt") && !path.equals("gravel") && isSurfaceBlock(path)
                        && intersectsCollision(world, pos, touch)) return true;
                }
            }
        }
        return false;
    }

    private static boolean isCaveBlock(BlockState state) {
        String path = Registries.BLOCK.getId(state.getBlock()).getPath();
        return path.equals("obsidian") || path.equals("crying_obsidian")
            || path.equals("nether_wart_block") || path.endsWith("_wool")
            || path.equals("stone") || path.equals("cobblestone")
            || path.equals("mossy_cobblestone") || path.equals("granite")
            || path.equals("diorite") || path.equals("andesite")
            || path.equals("tuff") || path.equals("calcite")
            || path.equals("dripstone_block") || path.equals("pointed_dripstone")
            || path.equals("deepslate") || path.equals("cobbled_deepslate")
            || path.equals("blackstone") || path.equals("basalt")
            || path.endsWith("_ore");
    }

    private static boolean isSurfaceBlock(String path) {
        return path.equals("grass_block") || path.equals("sand") || path.equals("red_sand")
            || path.equals("sandstone") || path.equals("red_sandstone")
            || path.equals("terracotta") || path.endsWith("_terracotta")
            || path.equals("podzol") || path.equals("mycelium")
            || path.equals("snow_block") || path.equals("ice")
            || path.equals("packed_ice") || path.equals("blue_ice")
            || path.equals("mud") || path.equals("clay")
            || path.endsWith("_planks") || path.endsWith("_log")
            || path.endsWith("_wood") || path.equals("moss_block");
    }

    private static boolean intersectsCollision(World world, BlockPos pos, Box box) {
        BlockState state = world.getBlockState(pos);
        if (state.getCollisionShape(world, pos).isEmpty()) return false;
        return state.getCollisionShape(world, pos).getBoundingBox().offset(pos).intersects(box);
    }

    private static void halt(ServerPlayerEntity bot) {
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
    }

    private static void haltHorizontal(ServerPlayerEntity bot) {
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
    }

    private static String key(ServerPlayerEntity bot) {
        return bot.getUuidAsString();
    }
}
