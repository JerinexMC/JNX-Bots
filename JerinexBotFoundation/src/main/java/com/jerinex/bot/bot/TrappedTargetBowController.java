package com.jerinex.bot.bot;

import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Opportunistic ranged combat. The bot only draws when it has line of sight,
 * usable arrows, sufficient range, and a reason to expect useful damage.
 * Every shot is followed by a short approach instead of stationary bow spam.
 */
public final class TrappedTargetBowController {
    private static final Map<UUID, ShotState> STATES = new HashMap<>();
    private static final Random RANDOM = new Random();

    private static final class ShotState {
        UUID target;
        int chargeTicks;
        int cooldown;
        int shotsInBurst;
        boolean charging;
        boolean opportunisticShot;
    }

    private TrappedTargetBowController() {}

    public static boolean tick(ServerPlayerEntity bot, LivingEntity target) {
        if (bot == null || target == null || !target.isAlive()) return false;

        double dx = target.getX() - bot.getX();
        double dz = target.getZ() - bot.getZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        if (horizontal < 4.0 || horizontal > 30.0) {
            reset(bot);
            return false;
        }

        int bowSlot = findItem(bot, Items.BOW);
        if (bowSlot < 0 || findArrow(bot) < 0) {
            reset(bot);
            return false;
        }

        ShotState state = STATES.get(bot.getUuid());
        if (state == null || !target.getUuid().equals(state.target)) {
            state = new ShotState();
            state.target = target.getUuid();
            state.opportunisticShot = horizontal >= 10.0 && RANDOM.nextFloat() < 0.18f;
            STATES.put(bot.getUuid(), state);
        }

        boolean targetLow = target.getHealth() <= 4.0f;
        double estimatedDamage = estimateFullChargeDamage(target);
        boolean lethalShot = estimatedDamage >= target.getHealth() + 0.01;
        boolean botNeedsDistance = bot.getHealth() <= 8.0f && horizontal >= 12.0;
        boolean alreadyCommitted = state.charging || state.cooldown > 0;
        boolean worthwhile = (targetLow && lethalShot)
            || (botNeedsDistance && estimatedDamage >= 2.0)
            || (horizontal >= 10.0 && estimatedDamage >= 3.0
                && (alreadyCommitted || state.opportunisticShot));

        if (!worthwhile) {
            reset(bot);
            return false;
        }

        HitResult sight = bot.getEntityWorld().raycast(new RaycastContext(
            bot.getEyePos(), target.getBoundingBox().getCenter(), RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE, bot));
        if (sight.getType() != HitResult.Type.MISS) {
            reset(bot);
            return false;
        }

        // After each release, step toward the opponent before considering another shot.
        if (state.cooldown > 0) {
            if (bot.isUsingItem() && bot.getActiveItem().isOf(Items.BOW)) bot.clearActiveItem();
            state.cooldown--;
            approach(bot, target, horizontal);
            aim(bot, target);
            return true;
        }

        equip(bot, bowSlot);
        aim(bot, target);
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);

        if (!bot.isUsingItem()) {
            bot.setCurrentHand(Hand.MAIN_HAND);
            state.charging = true;
            state.chargeTicks = 0;
            return true;
        }
        if (!bot.getActiveItem().isOf(Items.BOW)) {
            bot.clearActiveItem();
            state.charging = false;
            state.chargeTicks = 0;
            return true;
        }

        // Full draw is deliberately used: weak kits need the best damage their bow can do.
        if (++state.chargeTicks >= 20) {
            bot.stopUsingItem();
            state.charging = false;
            state.chargeTicks = 0;
            state.shotsInBurst++;
            state.opportunisticShot = false;
            // One shot, then close distance. Low-health lethal opportunities can get
            // a second shot, but the bot never camps at range firing endlessly.
            state.cooldown = 5 + RANDOM.nextInt(5);
            if (state.shotsInBurst >= 2 || (targetLow && !lethalShot)) {
                state.shotsInBurst = 0;
                state.cooldown += 8 + RANDOM.nextInt(7);
            }
        }
        return true;
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        ShotState state = STATES.remove(bot.getUuid());
        if (state != null && bot.isUsingItem() && bot.getActiveItem().isOf(Items.BOW)) {
            bot.clearActiveItem();
        }
    }

    private static double estimateFullChargeDamage(LivingEntity target) {
        // A fully drawn vanilla arrow deals about six raw damage before armor.
        // Use a conservative protection allowance for heavily armored targets so
        // the bot does not waste shots that are unlikely to matter.
        double raw = 6.0;
        double armor = Math.max(0.0, target.getArmor());
        double reduction = Math.min(20.0, Math.max(armor / 5.0, armor - raw / 2.0)) / 25.0;
        double protectionAllowance = armor >= 15.0 ? 0.65 : armor >= 8.0 ? 0.82 : 1.0;
        return raw * (1.0 - reduction) * protectionAllowance;
    }

    private static void approach(ServerPlayerEntity bot, LivingEntity target, double distance) {
        double dx = target.getX() - bot.getX();
        double dz = target.getZ() - bot.getZ();
        if (distance <= 4.5 || dx * dx + dz * dz < 0.0001) return;
        Vec3d toward = new Vec3d(dx, 0.0, dz).normalize();
        double speed = Math.min(0.24, Math.max(0.10, (distance - 3.0) * 0.035));
        bot.setVelocity(toward.x * speed, bot.getVelocity().y, toward.z * speed);
    }

    private static int findItem(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            if (bot.getInventory().getStack(i).isOf(item)) return i;
        }
        return -1;
    }

    private static int findArrow(ServerPlayerEntity bot) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (stack.isOf(Items.ARROW) || stack.isOf(Items.TIPPED_ARROW)
                || stack.isOf(Items.SPECTRAL_ARROW)) return i;
        }
        return -1;
    }

    private static void equip(ServerPlayerEntity bot, int slot) {
        if (slot >= 9) {
            int selected = bot.getInventory().getSelectedSlot();
            bot.getInventory().swapSlotWithHotbar(slot);
            slot = selected;
        }
        bot.getInventory().setSelectedSlot(slot);
    }

    private static void aim(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d from = bot.getEyePos();
        // Aim at the target's hitbox centre, not its eye point. Predict target
        // motion over the arrow's flight and solve the low ballistic arc instead
        // of adding a fixed pitch offset (which sends arrows over/under at range).
        Vec3d targetPoint = target.getBoundingBox().getCenter();
        Vec3d targetVelocity = target.getVelocity();
        double arrowSpeed = 3.0;
        double gravity = 0.05;
        double flightTicks = Math.sqrt(from.squaredDistanceTo(targetPoint)) / arrowSpeed;
        double dx = targetPoint.x - from.x;
        double dy = targetPoint.y - from.y;
        double dz = targetPoint.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double angle = 0.0;

        for (int i = 0; i < 4; i++) {
            Vec3d predicted = targetPoint.add(targetVelocity.multiply(flightTicks));
            dx = predicted.x - from.x;
            dy = predicted.y - from.y;
            dz = predicted.z - from.z;
            horizontal = Math.sqrt(dx * dx + dz * dz);
            if (horizontal < 1.0E-4) break;

            double speedSquared = arrowSpeed * arrowSpeed;
            double discriminant = speedSquared * speedSquared
                - gravity * (gravity * horizontal * horizontal + 2.0 * dy * speedSquared);
            if (discriminant <= 0.0) {
                angle = Math.atan2(dy, horizontal);
            } else {
                double tangent = (speedSquared - Math.sqrt(discriminant))
                    / (gravity * horizontal);
                angle = Math.atan(tangent);
            }
            double horizontalSpeed = arrowSpeed * Math.cos(angle);
            flightTicks = horizontal / Math.max(0.25, horizontalSpeed);
        }

        float yaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-angle * 180.0 / Math.PI);
        bot.setYaw(MathHelper.wrapDegrees(yaw));
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(MathHelper.clamp(pitch, -80.0f, 80.0f));
    }
}
