package com.jerinex.bot.bot;

import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Real vanilla bow shots against opponents who are actually caught in cobwebs. */
public final class TrappedTargetBowController {
    private static final Map<UUID, ShotState> STATES = new HashMap<>();
    private static final class ShotState {
        UUID target;
        int chargeTicks;
        int cooldown;
    }
    private TrappedTargetBowController() {}

    public static boolean tick(ServerPlayerEntity bot, LivingEntity target) {
        if (bot == null) return false;
        ShotState state = STATES.get(bot.getUuid());
        if (!isActuallyWebbed(target)) {
            if (state != null) {
                if (bot.isUsingItem() && bot.getActiveItem().isOf(Items.BOW)) bot.clearActiveItem();
                STATES.remove(bot.getUuid());
            }
            return false;
        }

        int bowSlot = findItem(bot, Items.BOW);
        if (bowSlot < 0 || findArrow(bot) < 0) {
            if (state != null && bot.isUsingItem() && bot.getActiveItem().isOf(Items.BOW)) bot.clearActiveItem();
            STATES.remove(bot.getUuid());
            return false;
        }
        if (state == null || !target.getUuid().equals(state.target)) {
            state = new ShotState();
            state.target = target.getUuid();
            STATES.put(bot.getUuid(), state);
        }
        equip(bot, bowSlot);

        double dx = target.getX() - bot.getX();
        double dz = target.getZ() - bot.getZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        if (horizontal > 3.0) {
            if (bot.isUsingItem() && bot.getActiveItem().isOf(Items.BOW)) bot.clearActiveItem();
            state.chargeTicks = 0;
            state.cooldown = 0;
            Vec3d toward = new Vec3d(dx, 0.0, dz).normalize()
                .multiply(Math.min(0.30, (horizontal - 3.0) * 0.14));
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setSprinting(false);
            bot.setVelocity(toward.x, bot.getVelocity().y, toward.z);
            aim(bot, target);
            return true;
        }

        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
        bot.setSprinting(false);
        aim(bot, target);

        HitResult hit = bot.getEntityWorld().raycast(new RaycastContext(
            bot.getEyePos(), target.getEyePos(), RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE, bot));
        if (hit.getType() != HitResult.Type.MISS) {
            if (bot.isUsingItem() && bot.getActiveItem().isOf(Items.BOW)) bot.clearActiveItem();
            state.chargeTicks = 0;
            return true;
        }
        if (state.cooldown > 0) {
            state.cooldown--;
            return true;
        }
        if (!bot.isUsingItem()) {
            bot.setCurrentHand(Hand.MAIN_HAND);
            state.chargeTicks = 0;
            return true;
        }
        if (!bot.getActiveItem().isOf(Items.BOW)) {
            bot.clearActiveItem();
            state.chargeTicks = 0;
            return true;
        }
        // BowItem's minimum draw power is reached on the third complete game tick.
        // Releasing after two ticks silently produces no arrow in Java 1.21.11.
        if (++state.chargeTicks >= 3) {
            // Vanilla release creates the projectile and applies real tipped-arrow effects.
            bot.stopUsingItem();
            state.chargeTicks = 0;
            // One release/restart tick avoids repeatedly trying to release on the
            // same tick and gives the server a clean use-item transition.
            state.cooldown = 1;
        }
        return true;
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        ShotState state = STATES.remove(bot.getUuid());
        if (state != null && bot.isUsingItem() && bot.getActiveItem().isOf(Items.BOW)) bot.clearActiveItem();
    }

    private static boolean isActuallyWebbed(LivingEntity target) {
        if (target == null || !target.isAlive()) return false;
        BlockPos feet = target.getBlockPos();
        var world = target.getEntityWorld();
        return world.getBlockState(feet).isOf(Blocks.COBWEB)
            || world.getBlockState(feet.up()).isOf(Blocks.COBWEB)
            || world.getBlockState(BlockPos.ofFloored(target.getEyePos())).isOf(Blocks.COBWEB);
    }

    private static int findItem(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++)
            if (bot.getInventory().getStack(i).isOf(item)) return i;
        return -1;
    }

    /** Only use a bow against a webbed target when a real harming tipped arrow exists.
     * Normal and spectral arrows must never trigger this controller's trapped-target bow loop.
     */
    private static int findArrow(ServerPlayerEntity bot) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (!stack.isOf(Items.TIPPED_ARROW)) continue;
            var contents = stack.get(DataComponentTypes.POTION_CONTENTS);
            if (contents == null) continue;
            for (var effect : contents.getEffects()) {
                if (effect.getEffectType().equals(StatusEffects.INSTANT_DAMAGE)) return i;
            }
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
        Vec3d lead = target.getEyePos().add(target.getVelocity().multiply(0.10));
        double dx = lead.x - from.x, dy = lead.y - from.y, dz = lead.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        bot.setYaw(MathHelper.wrapDegrees(yaw));
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
    }
}
