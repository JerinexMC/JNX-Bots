package com.jerinex.bot.bot;

import com.jerinex.bot.config.BotConfig;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.WindChargeEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Owns the short-lived movement response to a nearby opponent's launched wind charge.
 * It never changes the bot's hotbar or pitch; it only owns movement while dodging.
 */
public final class IncomingWindchargeController {
    private static final String ACTION_TAG = "jnx_incoming_windcharge_emergency";
    private static final double DETECTION_RANGE_SQUARED = 25.0;
    private static final long REPEAT_COOLDOWN_TICKS = 40L;
    private static final int DEFENSIVE_MOVEMENT_TICKS = 6;
    private static final int RECOVERY_TICKS = 2;
    private static final Random RANDOM = new Random();
    private static final Map<UUID, Brain> BRAINS = new HashMap<>();
    private static long currentTick;

    public enum EmergencyState {
        IDLE,
        THREAT_DETECTED,
        DEFENSIVE_MOVEMENT,
        RECOVERY,
        RESUME_AI
    }

    private static final class Brain {
        EmergencyState state = EmergencyState.IDLE;
        WindChargeEntity projectile;
        UUID opponent;
        long stateStartedTick;
        long cooldownUntilTick;
        Vec3d lastThreatPosition = Vec3d.ZERO;
        Vec3d lastThreatVelocity = Vec3d.ZERO;
    }

    private IncomingWindchargeController() {}

    /** Called only for a real server-side wind-charge entity spawn. */
    public static void onWindChargeLaunched(WindChargeEntity projectile) {
        if (!BotConfig.get().combatEnabled || projectile == null || !projectile.isAlive()) return;
        Entity owner = projectile.getOwner();
        if (!(owner instanceof PlayerEntity opponent) || !opponent.isAlive()
            || opponent.getHealth() > 8.0f) return;

        for (ServerPlayerEntity bot : BotManager.all()) {
            if (bot == null || !bot.isAlive()
                || bot.getEntityWorld() != projectile.getEntityWorld()
                || bot.isTeammate(opponent)
                || bot.squaredDistanceTo(projectile) > DETECTION_RANGE_SQUARED
                || isInsideCobweb(bot)) continue;

            Brain brain = BRAINS.computeIfAbsent(bot.getUuid(), ignored -> new Brain());
            if (brain.state != EmergencyState.IDLE || currentTick < brain.cooldownUntilTick) continue;

            brain.state = EmergencyState.THREAT_DETECTED;
            brain.projectile = projectile;
            brain.opponent = opponent.getUuid();
            brain.stateStartedTick = currentTick;
            brain.cooldownUntilTick = currentTick + REPEAT_COOLDOWN_TICKS;
            brain.lastThreatPosition = new Vec3d(projectile.getX(), projectile.getY(), projectile.getZ());
            brain.lastThreatVelocity = projectile.getVelocity();
            bot.getCommandTags().add(ACTION_TAG);
        }
    }

    /** Release any emergency ownership when the bot is removed, reset, or combat is disabled. */
    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        Brain brain = BRAINS.remove(bot.getUuid());
        bot.getCommandTags().remove(ACTION_TAG);
        if (brain != null) {
            brain.state = EmergencyState.IDLE;
            brain.projectile = null;
            brain.opponent = null;
        }
    }

    /**
     * Cobweb escape gets first ownership. This also clears the emergency tag
     * before any cobweb controller starts an inventory or movement sequence.
     */
    public static void cancelIfCobwebbed(ServerPlayerEntity bot) {
        if (bot == null || !isInsideCobweb(bot)) return;
        Brain brain = BRAINS.get(bot.getUuid());
        if (brain != null && brain.state != EmergencyState.IDLE) finish(bot, brain);
    }

    /** @return true while the emergency controller owns this bot's movement. */
    public static boolean tick(ServerPlayerEntity bot, long tick) {
        currentTick = Math.max(currentTick, tick);
        if (bot == null || !bot.isAlive()) return false;

        Brain brain = BRAINS.get(bot.getUuid());
        if (brain == null || brain.state == EmergencyState.IDLE) return false;
        if (isInsideCobweb(bot)) {
            finish(bot, brain);
            return false;
        }

        switch (brain.state) {
            case THREAT_DETECTED -> {
                brain.state = EmergencyState.DEFENSIVE_MOVEMENT;
                brain.stateStartedTick = tick;
                applyEvasiveMovement(bot, brain);
                return true;
            }
            case DEFENSIVE_MOVEMENT -> {
                if (tick - brain.stateStartedTick >= DEFENSIVE_MOVEMENT_TICKS) {
                    brain.state = EmergencyState.RECOVERY;
                    brain.stateStartedTick = tick;
                    bot.forwardSpeed = 0.0f;
                    bot.sidewaysSpeed = 0.0f;
                    bot.setSprinting(false);
                    return true;
                }
                applyEvasiveMovement(bot, brain);
                return true;
            }
            case RECOVERY -> {
                if (tick - brain.stateStartedTick >= RECOVERY_TICKS) {
                    brain.state = EmergencyState.RESUME_AI;
                }
                return true;
            }
            case RESUME_AI -> {
                finish(bot, brain);
                return false;
            }
            case IDLE -> {
                return false;
            }
        }
        return false;
    }

    private static void applyEvasiveMovement(ServerPlayerEntity bot, Brain brain) {
        WindChargeEntity projectile = brain.projectile;
        if (projectile != null && projectile.isAlive()) {
            brain.lastThreatPosition = new Vec3d(projectile.getX(), projectile.getY(), projectile.getZ());
            brain.lastThreatVelocity = projectile.getVelocity();
        }

        Vec3d velocity = new Vec3d(brain.lastThreatVelocity.x, 0.0, brain.lastThreatVelocity.z);
        Vec3d relative = new Vec3d(
            bot.getX() - brain.lastThreatPosition.x,
            0.0,
            bot.getZ() - brain.lastThreatPosition.z
        );
        double travelTime = velocity.lengthSquared() > 1.0E-5
            ? MathHelper.clamp(-relative.dotProduct(velocity) / velocity.lengthSquared(), 0.0, 1.25)
            : 0.0;
        Vec3d closestThreatPoint = brain.lastThreatPosition.add(velocity.multiply(travelTime));
        Vec3d away = new Vec3d(
            bot.getX() - closestThreatPoint.x,
            0.0,
            bot.getZ() - closestThreatPoint.z
        );

        if (away.lengthSquared() < 1.0E-4) {
            if (velocity.lengthSquared() > 1.0E-5) {
                away = new Vec3d(-velocity.z, 0.0, velocity.x);
                if (RANDOM.nextBoolean()) away = away.multiply(-1.0);
            } else {
                away = new Vec3d(RANDOM.nextBoolean() ? 1.0 : -1.0, 0.0,
                    RANDOM.nextBoolean() ? 1.0 : -1.0);
            }
        }
        if (away.lengthSquared() > 1.0E-4) away = away.normalize().multiply(0.34);

        Vec3d current = new Vec3d(bot.getVelocity().x, 0.0, bot.getVelocity().z);
        Vec3d next = current.multiply(0.35).add(away);
        if (next.lengthSquared() > 0.42 * 0.42) next = next.normalize().multiply(0.42);

        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setVelocity(next.x, bot.getVelocity().y, next.z);
        bot.setSprinting(true);
    }

    private static boolean isInsideCobweb(ServerPlayerEntity bot) {
        Box body = bot.getBoundingBox();
        int minX = MathHelper.floor(body.minX);
        int minY = MathHelper.floor(body.minY);
        int minZ = MathHelper.floor(body.minZ);
        int maxX = MathHelper.floor(body.maxX - 1.0E-7);
        int maxY = MathHelper.floor(body.maxY - 1.0E-7);
        int maxZ = MathHelper.floor(body.maxZ - 1.0E-7);
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (bot.getEntityWorld().getBlockState(pos).isOf(Blocks.COBWEB)
                        && body.intersects(x, y, z, x + 1.0, y + 1.0, z + 1.0)) return true;
                }
            }
        }
        return false;
    }

    private static void finish(ServerPlayerEntity bot, Brain brain) {
        bot.getCommandTags().remove(ACTION_TAG);
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        brain.state = EmergencyState.IDLE;
        brain.projectile = null;
        brain.opponent = null;
        brain.stateStartedTick = 0L;
        brain.lastThreatPosition = Vec3d.ZERO;
        brain.lastThreatVelocity = Vec3d.ZERO;
    }
}
