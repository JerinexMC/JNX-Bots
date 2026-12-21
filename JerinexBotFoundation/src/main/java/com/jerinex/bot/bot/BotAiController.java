package com.jerinex.bot.bot;

import com.jerinex.bot.config.BotConfig;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.registry.Registries;
import net.minecraft.item.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class BotAiController {
    private static final Map<String, UUID> TARGETS = new HashMap<>();
    private static final Map<String, Integer> ATTACK_DELAYS = new HashMap<>();

    private BotAiController() {}

    public static void setTarget(String botName, PlayerEntity target) {
        TARGETS.put(key(botName), target.getUuid());
    }

    public static void clearTarget(String botName) {
        TARGETS.remove(key(botName));
        ATTACK_DELAYS.remove(key(botName));
        ServerPlayerEntity bot = BotManager.get(botName);
        if (bot != null) {
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setSprinting(false);
        }
    }

    public static void removeState(String botName) {
        TARGETS.remove(key(botName));
        ATTACK_DELAYS.remove(key(botName));
    }

    public static void tick(MinecraftServer server) {
        for (ServerPlayerEntity bot : BotManager.all()) {
            if (bot == null || !bot.isAlive()) continue;

            String name = bot.getName().getString();
            String id = key(name);
            if (!isSwordKit(bot)) {
                bot.forwardSpeed = 0.0f;
                bot.sidewaysSpeed = 0.0f;
                bot.setSprinting(false);
                continue;
            }

            PlayerEntity target = resolveTarget(bot, server, id);
            if (target == null || !target.isAlive()) {
                bot.forwardSpeed = 0.0f;
                bot.sidewaysSpeed = 0.0f;
                bot.setSprinting(false);
                continue;
            }

            aimAt(bot, target);

            double distanceSquared = bot.squaredDistanceTo(target);
            double range = BotConfig.get().swordAutoAttackRange;
            if (BotConfig.get().swordAutoAttackEnabled
                && !hasHigherPriorityAction(bot)
                && distanceSquared <= range * range
                && bot.canSee(target)
                && isFacingTarget(bot, target, 8.0f)) {
                int delay = ATTACK_DELAYS.getOrDefault(id, 0);
                if (delay <= 0) {
                    bot.attack(target);
                    bot.swingHand(net.minecraft.util.Hand.MAIN_HAND);
                    ATTACK_DELAYS.put(id, 10);
                } else {
                    ATTACK_DELAYS.put(id, delay - 1);
                }
            } else {
                ATTACK_DELAYS.put(id, Math.max(0, ATTACK_DELAYS.getOrDefault(id, 0) - 1));
            }

            // Keep a small gap so the bot does not continually push into the target.
            double horizontalDistance = Math.sqrt(
                Math.pow(target.getX() - bot.getX(), 2) +
                Math.pow(target.getZ() - bot.getZ(), 2)
            );
            if (horizontalDistance > 2.65) {
                double dx = target.getX() - bot.getX();
                double dz = target.getZ() - bot.getZ();
                double length = Math.sqrt(dx * dx + dz * dz);
                if (length > 0.001) {
                    dx /= length;
                    dz /= length;
                    bot.forwardSpeed = 1.0f;
                    bot.sidewaysSpeed = 0.0f;
                    bot.setSprinting(true);
                    double acceleration = bot.isOnGround() ? 0.045 : 0.012;
                    bot.addVelocity(dx * acceleration, 0.0, dz * acceleration);
                }
            } else {
                bot.forwardSpeed = 0.0f;
                bot.sidewaysSpeed = 0.0f;
                bot.setSprinting(false);
            }
        }
    }

    private static boolean isSwordKit(ServerPlayerEntity bot) {
        for (int slot = 0; slot < bot.getInventory().size(); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty()) continue;
            String item = Registries.ITEM.getId(stack.getItem()).getPath();
            if (item.equals("shield") || item.equals("cobweb") || item.equals("wind_charge")
                || item.equals("spear") || item.equals("trident")
                || item.equals("potion") || item.equals("splash_potion") || item.equals("lingering_potion")) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasHigherPriorityAction(ServerPlayerEntity bot) {
        var tags = bot.getCommandTags();
        return tags.contains("botrinex_action_priority")
            || tags.contains("jnx_hit_select")
            || tags.contains("jnx_uppercut_windup")
            || tags.contains("jnx_p_crit_gate")
            || tags.contains("jnx_falling_sprint")
            || tags.contains("jnx_combo_escape")
            || tags.contains("jnx_backstab")
            || tags.contains("jnx_reposition");
    }

    private static PlayerEntity resolveTarget(ServerPlayerEntity bot, MinecraftServer server, String id) {
        UUID targetId = TARGETS.get(id);
        if (targetId != null) {
            PlayerEntity explicit = bot.getEntityWorld().getPlayerByUuid(targetId);
            if (explicit != null && explicit.isAlive() && explicit != bot) return explicit;
            TARGETS.remove(id);
        }

        if (!BotConfig.get().swordAutoTargetEnabled) return null;

        PlayerEntity closest = null;
        double closestDistance = BotConfig.get().maxTargetDistance * BotConfig.get().maxTargetDistance;
        for (PlayerEntity candidate : bot.getEntityWorld().getPlayers()) {
            if (candidate == bot || !candidate.isAlive() || BotManager.get(candidate.getName().getString()) != null) continue;
            double distance = bot.squaredDistanceTo(candidate);
            if (distance < closestDistance) {
                closestDistance = distance;
                closest = candidate;
            }
        }
        if (closest != null) TARGETS.put(id, closest.getUuid());
        return closest;
    }

    private static void aimAt(ServerPlayerEntity bot, PlayerEntity target) {
        Vec3d from = bot.getEyePos();
        Vec3d to = target.getEyePos();
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float wantedYaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float wantedPitch = (float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        bot.setYaw(approachAngle(bot.getYaw(), wantedYaw, 24.0f));
        bot.setHeadYaw(approachAngle(bot.getHeadYaw(), wantedYaw, 30.0f));
        bot.setPitch(approachAngle(bot.getPitch(), wantedPitch, 20.0f));
    }

    private static boolean isFacingTarget(ServerPlayerEntity bot, PlayerEntity target, float tolerance) {
        Vec3d look = bot.getRotationVec(1.0f).normalize();
        Vec3d toTarget = target.getEyePos().subtract(bot.getEyePos()).normalize();
        double dot = MathHelper.clamp(look.dotProduct(toTarget), -1.0, 1.0);
        double angle = Math.toDegrees(Math.acos(dot));
        return angle <= tolerance;
    }

    private static float approachAngle(float current, float target, float maxStep) {
        float difference = MathHelper.wrapDegrees(target - current);
        return current + MathHelper.clamp(difference, -maxStep, maxStep);
    }

    private static String key(String name) {
        return name.toLowerCase(java.util.Locale.ROOT);
    }
}
