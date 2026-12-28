package com.jerinex.bot.bot;

import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/** Handles the teammate sprint-hit used to push the lead bot toward its opponent. */
public final class BoostingController {
    private BoostingController() {}

    /**
     * Controls the helper bot while the lead bot is being boosted.
     * Returns true while this helper owns movement for the current tick.
     */
    public static boolean tick(ServerPlayerEntity helper, ServerPlayerEntity boosted, LivingEntity opponent) {
        if (helper == null || boosted == null || opponent == null
            || !helper.isAlive() || !boosted.isAlive() || !opponent.isAlive()
            || helper == boosted || helper.isUsingItem()) {
            return false;
        }

        double boostedDistance = Math.sqrt(boosted.squaredDistanceTo(opponent));
        double helperDistance = Math.sqrt(helper.squaredDistanceTo(opponent));

        // Both members of this boosting pair must be in the opponent's 4-block range.
        if (boostedDistance <= 4.0 && helperDistance <= 4.0) return false;

        Vec3d towardOpponent = new Vec3d(
            opponent.getX() - boosted.getX(),
            0.0,
            opponent.getZ() - boosted.getZ()
        );
        if (towardOpponent.lengthSquared() < 1.0E-6) return false;
        towardOpponent = towardOpponent.normalize();

        // Stay behind the lead bot so the sprint-hit knockback sends it toward the opponent.
        Vec3d desiredPosition = new Vec3d(boosted.getX(), helper.getY(), boosted.getZ())
            .subtract(towardOpponent.multiply(1.10));
        Vec3d movement = desiredPosition.subtract(new Vec3d(helper.getX(), helper.getY(), helper.getZ()));
        double positionDistance = movement.horizontalLength();

        Vec3d look = boosted.getEyePos().subtract(helper.getEyePos());
        float yaw = (float) (Math.atan2(look.z, look.x) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) (-Math.atan2(look.y, Math.max(0.001, look.horizontalLength())) * 180.0 / Math.PI);
        helper.setYaw(yaw);
        helper.setHeadYaw(yaw);
        helper.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
        helper.setSprinting(true);
        helper.forwardSpeed = 0.0f;
        helper.sidewaysSpeed = 0.0f;

        Vec3d helperToBoosted = new Vec3d(
            boosted.getX() - helper.getX(),
            boosted.getY() - helper.getY(),
            boosted.getZ() - helper.getZ()
        );
        boolean behindAndAligned = helperToBoosted.horizontalLengthSquared() > 1.0E-6
            && helperToBoosted.normalize().dotProduct(towardOpponent) >= 0.55;
        double hitDistance = Math.sqrt(helper.squaredDistanceTo(boosted));

        if (behindAndAligned && hitDistance <= 2.8) {
            helper.setVelocity(0.0, helper.getVelocity().y, 0.0);
            // Keep sprint active at the exact attack tick to apply sprint knockback.
            if (helper.isOnGround() && helper.getAttackCooldownProgress(0.5f) >= 0.90f
                && helper.canSee(boosted)) {
                helper.attack(boosted);
                helper.swingHand(net.minecraft.util.Hand.MAIN_HAND);
            }
        } else if (positionDistance > 0.20) {
            Vec3d horizontalMovement = movement.normalize()
                .multiply(Math.min(0.34, Math.max(0.12, positionDistance * 0.18)));
            helper.setVelocity(horizontalMovement.x, helper.getVelocity().y, horizontalMovement.z);
        } else {
            helper.setVelocity(0.0, helper.getVelocity().y, 0.0);
        }

        return true;
    }
}
