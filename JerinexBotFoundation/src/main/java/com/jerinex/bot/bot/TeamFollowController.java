package com.jerinex.bot.bot;

import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Keeps team bots in a loose, human-looking escort position until combat starts. */
public final class TeamFollowController {
    private static final Map<UUID, Follow> FOLLOWERS = new HashMap<>();
    private static final class Follow {
        final String team;
        final UUID target;
        final int side;
        Follow(String team, UUID target, int side) { this.team = team; this.target = target; this.side = side; }
    }

    private TeamFollowController() {}

    public static int followTeam(String team, ServerPlayerEntity target) {
        int count = 0;
        for (ServerPlayerEntity bot : BotManager.all()) {
            if (bot == null || !bot.isAlive() || !bot.isTeammate(target)) continue;
            FOLLOWERS.put(bot.getUuid(), new Follow(team, target.getUuid(), bot.getUuid().getLeastSignificantBits() % 2 == 0 ? -1 : 1));
            count++;
        }
        return count;
    }

    public static int unfollowTeam(String team) {
        int before = FOLLOWERS.size();
        FOLLOWERS.entrySet().removeIf(entry -> entry.getValue().team.equalsIgnoreCase(team));
        return before - FOLLOWERS.size();
    }

    /** Returns true while a bot is being moved by this controller. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity combatTarget) {
        Follow follow = FOLLOWERS.get(bot.getUuid());
        if (follow == null) return false;
        if (combatTarget != null && combatTarget.isAlive() && !bot.isTeammate(combatTarget)) {
            FOLLOWERS.remove(bot.getUuid());
            return false;
        }
        var entity = bot.getEntityWorld().getEntity(follow.target);
        if (!(entity instanceof ServerPlayerEntity player) || !player.isAlive() || !bot.isTeammate(player)) {
            FOLLOWERS.remove(bot.getUuid());
            return false;
        }

        double yaw = Math.toRadians(player.getYaw());
        Vec3d forward = new Vec3d(-Math.sin(yaw), 0.0, Math.cos(yaw));
        Vec3d side = new Vec3d(-forward.z, 0.0, forward.x);
        Vec3d desired = new Vec3d(player.getX(), bot.getY(), player.getZ())
            .add(forward.multiply(-1.35)).add(side.multiply(follow.side * 1.25));
        Vec3d delta = desired.subtract(new Vec3d(bot.getX(), bot.getY(), bot.getZ()));
        double distance = delta.horizontalLength();

        Vec3d lookPoint = new Vec3d(player.getX(), player.getY(), player.getZ()).add(player.getVelocity().multiply(2.0)).add(0.0, 1.0, 0.0);
        Vec3d look = lookPoint.subtract(bot.getEyePos());
        float targetYaw = (float)(Math.atan2(look.z, look.x) * 180.0 / Math.PI) - 90.0f;
        float targetPitch = (float)(-Math.atan2(look.y, Math.max(0.001, look.horizontalLength())) * 180.0 / Math.PI);
        bot.setYaw(approach(bot.getYaw(), targetYaw, 8.0f));
        bot.setHeadYaw(approach(bot.getHeadYaw(), targetYaw, 10.0f));
        bot.setPitch(approach(bot.getPitch(), targetPitch, 5.0f));

        if (distance > 0.75) {
            Vec3d movement = delta.normalize().multiply(Math.min(0.28, distance * 0.12));
            bot.setVelocity(movement.x, bot.getVelocity().y, movement.z);
        } else {
            bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
        }
        bot.setSprinting(true);
        if (bot.isOnGround()) bot.jump();
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        return true;
    }

    private static float approach(float current, float target, float step) {
        return current + MathHelper.clamp(MathHelper.wrapDegrees(target - current), -step, step);
    }
}
