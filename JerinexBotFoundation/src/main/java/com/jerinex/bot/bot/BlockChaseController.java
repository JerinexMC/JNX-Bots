package com.jerinex.bot.bot;

import com.jerinex.bot.bot.BotPlacedBlockTracker;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Emergency block-chase for Medium and Hard bots against weakened opponents.
 * Blocks are consumed directly from any inventory slot; they do not need to be
 * moved to the hotbar first.
 */
public final class BlockChaseController {
    private static final Map<UUID, ChaseState> STATES = new HashMap<>();

    private BlockChaseController() {}

    private static final class ChaseState {
        double takeoffY;
        boolean active;
        boolean placedThisJump;
        int lookDownTicks;
        float previousPitch;
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        ChaseState state = STATES.remove(bot.getUuid());
        if (state != null && state.lookDownTicks > 0) bot.setPitch(state.previousPitch);
    }

    public static boolean tick(ServerPlayerEntity bot, LivingEntity target) {
        double dx = target.getX() - bot.getX();
        double dz = target.getZ() - bot.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz);
        boolean healthEligible = bot.isAlive() && target.isAlive()
            && target.getY() > bot.getY() + 0.5
            // Two-heart advantage: Minecraft health is measured in HP (2 HP per heart).
            && bot.getHealth() >= target.getHealth() + 4.0f
            && !bot.isUsingItem() && !bot.isTouchingWater() && !bot.isInLava()
            && !bot.hasVehicle() && !isCobwebbed(bot);

        ChaseState state = STATES.get(bot.getUuid());
        // Start the elevated-target block chase only when the opponent is
        // meaningfully separated; once committed, keep the chase until close range.
        if (!healthEligible || (state == null && distance < 4.0)
            || (state != null && distance <= 3.0)) {
            reset(bot);
            return false;
        }

        // Never tower into a blocked one-block head cell; let mining chase clear it first.
        if (!bot.getEntityWorld().getBlockState(bot.getBlockPos().up()).isAir()) {
            reset(bot);
            return false;
        }

        if (state == null) {
            if (!bot.isOnGround() || findBlockSlot(bot, bot.getBlockPos().down()) < 0) return false;
            state = new ChaseState();
            state.active = true;
            state.takeoffY = bot.getY();
            STATES.put(bot.getUuid(), state);
            bot.setSprinting(true);
            bot.jump();
        } else if (bot.isOnGround()) {
            if (!state.placedThisJump) {
                reset(bot);
                return false;
            }
            state.placedThisJump = false;
            state.takeoffY = bot.getY();
            bot.setSprinting(true);
            bot.jump();
        }

        if (state.lookDownTicks > 0) {
            bot.setPitch(90.0f);
            state.lookDownTicks--;
            if (state.lookDownTicks == 0) bot.setPitch(state.previousPitch);
        }

        // Place on the descending part of the bunny hop when the player's
        // feet are about 1.1 blocks above the nearest solid ground surface.
        int groundTopY = findGroundTopY(bot.getEntityWorld(), bot.getBlockPos().down());
        double groundGap = groundTopY == Integer.MIN_VALUE
            ? Double.POSITIVE_INFINITY : bot.getY() - groundTopY;
        if (!state.placedThisJump && bot.getVelocity().y < 0.0
            && groundGap > 0.0 && groundGap <= 1.1) {
            Vec3d chaseDirection = new Vec3d(dx, 0.0, dz);
            if (chaseDirection.lengthSquared() > 1.0E-5) chaseDirection = chaseDirection.normalize();
            // The bot is still moving while descending. Placing directly under
            // its current X/Z makes it run off the block before it can land.
            // Predict a short landing point ahead and only use it when it has
            // real support at the same surface height; otherwise fall back underfoot.
            double landingLead = 0.60;
            int placeX = MathHelper.floor(bot.getX() + chaseDirection.x * landingLead);
            int placeZ = MathHelper.floor(bot.getZ() + chaseDirection.z * landingLead);
            BlockPos placePos = new BlockPos(placeX, groundTopY, placeZ);
            int aheadTopY = findGroundTopY(bot.getEntityWorld(), placePos.down());
            if (aheadTopY == Integer.MIN_VALUE || Math.abs(aheadTopY - groundTopY) > 1
                || !bot.getEntityWorld().getBlockState(new BlockPos(placeX, aheadTopY, placeZ)).isReplaceable()
                || !bot.getEntityWorld().getBlockState(new BlockPos(placeX, aheadTopY - 1, placeZ))
                    .isSolidBlock(bot.getEntityWorld(), new BlockPos(placeX, aheadTopY - 1, placeZ))) {
                placePos = new BlockPos(MathHelper.floor(bot.getX()), groundTopY, MathHelper.floor(bot.getZ()));
            } else {
                placePos = new BlockPos(placeX, aheadTopY, placeZ);
            }
            int slot = findBlockSlot(bot, placePos);
            if (slot < 0) {
                reset(bot);
                return false;
            }
            PlayerInventory inventory = bot.getInventory();
            ItemStack stack = inventory.getStack(slot);
            BlockState blockState = ((BlockItem) stack.getItem()).getBlock().getDefaultState();
            var world = bot.getEntityWorld();
            if (world.getBlockState(placePos).isReplaceable()
                && world.getBlockState(placePos.down()).isSolidBlock(world, placePos.down())
                && blockState.isFullCube(world, placePos)
                && world.setBlockState(placePos, blockState, 3)) {
            BotPlacedBlockTracker.record(world, placePos);
                boolean ice = stack.isOf(Items.ICE) || stack.isOf(Items.PACKED_ICE)
                    || stack.isOf(Items.BLUE_ICE);
                state.previousPitch = bot.getPitch();
                state.lookDownTicks = 2;
                bot.setPitch(90.0f);
                stack.decrement(1);
                inventory.markDirty();
                bot.playerScreenHandler.sendContentUpdates();
                world.playSound(null, placePos,
                    ice ? SoundEvents.BLOCK_GLASS_PLACE : SoundEvents.BLOCK_STONE_PLACE,
                    SoundCategory.BLOCKS, 0.9f, ice ? 1.15f : 0.95f);
                state.placedThisJump = true;
            }
        }

        Vec3d toward = new Vec3d(dx, 0.0, dz);
        if (toward.lengthSquared() > 0.0001) {
            toward = toward.normalize();
            float yaw = (float) (Math.atan2(-toward.x, toward.z) * 180.0 / Math.PI);
            bot.setYaw(yaw);
            bot.setHeadYaw(yaw);
            Vec3d current = bot.getVelocity();
            // Ease off after placing so the bot stays over the predicted block
            // long enough to land and begin the next jump.
            double horizontalSpeed = state.placedThisJump ? 0.12 : 0.30;
            bot.setVelocity(toward.x * horizontalSpeed, current.y, toward.z * horizontalSpeed);
        }
        bot.setSprinting(true);
        return true;
    }

    private static int findGroundTopY(net.minecraft.world.World world, BlockPos start) {
        for (int offset = 0; offset < 128; offset++) {
            BlockPos candidate = start.down(offset);
            if (candidate.getY() <= world.getBottomY()) break;
            BlockState state = world.getBlockState(candidate);
            if (!state.getCollisionShape(world, candidate).isEmpty()
                && state.isSolidBlock(world, candidate)) return candidate.getY() + 1;
        }
        return Integer.MIN_VALUE;
    }

    private static int findBlockSlot(ServerPlayerEntity bot, BlockPos pos) {
        PlayerInventory inventory = bot.getInventory();
        int bestSlot = -1;
        int bestPriority = Integer.MAX_VALUE;
        for (int slot = 0; slot < Math.min(36, inventory.size()); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) continue;
            BlockState state = blockItem.getBlock().getDefaultState();
            if (!state.isFullCube(bot.getEntityWorld(), pos)) continue;
            if (blockItem.getBlock() == Blocks.TNT || blockItem.getBlock() == Blocks.MAGMA_BLOCK
                || blockItem.getBlock() == Blocks.CACTUS || blockItem.getBlock() == Blocks.SLIME_BLOCK
                || blockItem.getBlock() == Blocks.HONEY_BLOCK) continue;

            int priority = stack.isOf(Items.BLUE_ICE) ? 0
                : stack.isOf(Items.PACKED_ICE) ? 1
                : stack.isOf(Items.ICE) ? 2 : 3;
            if (priority < bestPriority) {
                bestPriority = priority;
                bestSlot = slot;
                if (priority == 0) break;
            }
        }
        return bestSlot;
    }

    private static boolean isCobwebbed(ServerPlayerEntity bot) {
        BlockPos feet = bot.getBlockPos();
        return bot.getEntityWorld().getBlockState(feet).isOf(Blocks.COBWEB)
            || bot.getEntityWorld().getBlockState(feet.up()).isOf(Blocks.COBWEB);
    }
}
