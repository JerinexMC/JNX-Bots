package com.jerinex.bot.bot;

import com.jerinex.bot.bot.BotPlacedBlockTracker;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Helps a pursuing bot climb a tall terrain obstruction between it and a higher target.
 * Wind charges are tried first; otherwise the bot repeatedly jump-places blocks beneath itself.
 */
public final class MountainChaseController {
    private static final Map<UUID, ClimbState> STATES = new HashMap<>();
    private static final int MAX_SCAN_HEIGHT = 12;

    private MountainChaseController() {}

    private static final class ClimbState {
        int windChargeAttempts;
        int windChargeCooldown;
        boolean placedThisJump;
        boolean ownsPitch;
        float previousPitch;
        int waitTicks;
        int selectedSlot = -1;
        int sourceSlot = -1;
        boolean swapped;
        int treeRepositionTicks;
        int treeSideSign = 1;
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        ClimbState state = STATES.remove(bot.getUuid());
        if (state != null) restoreInventory(bot, state);
        if (state != null && state.ownsPitch) bot.setPitch(state.previousPitch);
    }

    /** Returns true while a detected climb owns the bot's movement. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity target) {
        if (bot == null || target == null || !bot.isAlive() || !target.isAlive()
            || bot.isUsingItem() || bot.isTouchingWater() || bot.isInLava()
            || bot.hasVehicle() || isCobwebbed(bot)) {
            reset(bot);
            return false;
        }

        ClimbState state = STATES.get(bot.getUuid());
        int obstacleTop = findObstacleTop(bot, target);
        boolean obstacleStillBlocks = obstacleTop != Integer.MIN_VALUE
            && bot.getY() < obstacleTop + 1.15;
        if (state == null) {
            if (!obstacleStillBlocks) return false;
            state = new ClimbState();
            STATES.put(bot.getUuid(), state);
        } else if (!obstacleStillBlocks && bot.getY() >= obstacleTopOrCurrent(obstacleTop, bot) + 0.5) {
            reset(bot);
            return false;
        }

        // Once above the obstruction, hand movement back to normal pursuit immediately.
        if (obstacleTop != Integer.MIN_VALUE && bot.getY() >= obstacleTop + 1.15) {
            reset(bot);
            return false;
        }

        bot.setSprinting(false);
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        if (toward.lengthSquared() > 1.0E-5) {
            float yaw = (float) (Math.atan2(-toward.x, toward.z) * 180.0 / Math.PI);
            bot.setYaw(yaw);
            bot.setHeadYaw(yaw);
        }

        // Trees need a lateral approach: a wind charge fired directly beneath
        // leaves/logs is wasted because the bot's head collides with the canopy.
        boolean treeAhead = hasTreeObstacleAhead(bot, target);
        boolean headBlocked = isHeadSpaceBlocked(bot);
        if (treeAhead && headBlocked) {
            if (state.treeRepositionTicks <= 0) {
                state.treeRepositionTicks = 10 + bot.getRandom().nextInt(7);
                state.treeSideSign = bot.getRandom().nextBoolean() ? 1 : -1;
            }
            state.treeRepositionTicks--;
            Vec3d side = new Vec3d(-toward.z, 0.0, toward.x)
                .multiply(0.24 * state.treeSideSign);
            bot.setSprinting(true);
            bot.setVelocity(side.x, bot.getVelocity().y, side.z);
            // Do not consume the one wind-charge attempt while the canopy blocks it.
            return true;
        }
        state.treeRepositionTicks = 0;

        if (state.waitTicks > 0) {
            state.waitTicks--;
            return true;
        }

        if (state.windChargeCooldown > 0) state.windChargeCooldown--;
        if (state.windChargeAttempts < 3 && state.windChargeCooldown <= 0 && bot.isOnGround()) {
            int chargeSlot = findItemSlot(bot, Items.WIND_CHARGE);
            if (chargeSlot >= 0) {
                if (!state.ownsPitch) {
                    state.previousPitch = bot.getPitch();
                    state.ownsPitch = true;
                    state.selectedSlot = bot.getInventory().getSelectedSlot();
                    state.sourceSlot = chargeSlot;
                    state.swapped = chargeSlot >= 9;
                    if (state.swapped) {
                        bot.getInventory().swapSlotWithHotbar(chargeSlot);
                        chargeSlot = state.selectedSlot;
                    }
                }
                bot.getInventory().setSelectedSlot(state.selectedSlot >= 0 ? state.selectedSlot : chargeSlot);
                // Aim steeply down but retain a small forward component into the
                // obstruction; a perfectly vertical blast wastes the climb impulse.
                bot.setPitch(77.0f);
                bot.setHeadYaw(bot.getYaw());
                bot.jump();
                var result = bot.interactionManager.interactItem(bot, bot.getEntityWorld(),
                    bot.getMainHandStack(), Hand.MAIN_HAND);
                if (result.isAccepted()) {
                    state.windChargeAttempts++;
                    state.windChargeCooldown = 10;
                    state.waitTicks = 2; // controller is sampled every five server ticks.
                    return true;
                }
                state.windChargeCooldown = 5;
            }
        }

        if (!state.placedThisJump && bot.isOnGround()) {
            int blockSlot = findBlockSlot(bot);
            if (blockSlot < 0) {
                reset(bot);
                return false;
            }
            state.placedThisJump = false;
            bot.jump();
            return true;
        }

        if (!state.placedThisJump && bot.getVelocity().y < 0.0) {
            int groundTopY = findGroundTopY(bot, bot.getBlockPos().down());
            double gap = groundTopY == Integer.MIN_VALUE
                ? Double.POSITIVE_INFINITY : bot.getY() - groundTopY;
            if (gap > 0.0 && gap <= 1.1) {
                BlockPos placePos = new BlockPos(MathHelper.floor(bot.getX()), groundTopY,
                    MathHelper.floor(bot.getZ()));
                int slot = findBlockSlot(bot);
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
                    stack.decrement(1);
                    inventory.markDirty();
                    bot.playerScreenHandler.sendContentUpdates();
                    state.placedThisJump = true;
                    state.waitTicks = 1;
                }
            }
        }

        if (bot.isOnGround() && state.placedThisJump) {
            state.placedThisJump = false;
            bot.jump();
        }
        return true;
    }

    private static boolean hasTreeObstacleAhead(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        if (toward.lengthSquared() < 1.0E-5) return false;
        toward = toward.normalize();
        var world = bot.getEntityWorld();
        BlockPos base = bot.getBlockPos();
        for (double distance : new double[] {0.8, 1.3, 1.8, 2.3}) {
            int x = MathHelper.floor(bot.getX() + toward.x * distance);
            int z = MathHelper.floor(bot.getZ() + toward.z * distance);
            for (int y = 0; y <= 7; y++) {
                BlockState block = world.getBlockState(new BlockPos(x, base.getY() + y, z));
                if (block.isIn(BlockTags.LOGS) || block.isIn(BlockTags.LEAVES)) return true;
            }
        }
        return false;
    }

    private static boolean isHeadSpaceBlocked(ServerPlayerEntity bot) {
        var world = bot.getEntityWorld();
        BlockPos feet = bot.getBlockPos();
        for (int y = 1; y <= 3; y++) {
            BlockPos pos = feet.up(y);
            BlockState state = world.getBlockState(pos);
            if (!state.getCollisionShape(world, pos).isEmpty()) return true;
        }
        return false;
    }

    private static int obstacleTopOrCurrent(int obstacleTop, ServerPlayerEntity bot) {
        return obstacleTop == Integer.MIN_VALUE ? MathHelper.floor(bot.getY()) : obstacleTop;
    }

    private static int findObstacleTop(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d direction = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        if (direction.lengthSquared() < 1.0E-5) return Integer.MIN_VALUE;
        direction = direction.normalize();
        double horizontalDistance = Math.sqrt(bot.squaredDistanceTo(target));
        int highest = Integer.MIN_VALUE;
        boolean blocked = false;
        for (double distance : new double[] {0.75, 1.15, 1.55, 1.95}) {
            if (distance > horizontalDistance - 0.25) break;
            int x = MathHelper.floor(bot.getX() + direction.x * distance);
            int z = MathHelper.floor(bot.getZ() + direction.z * distance);
            for (int yOffset = 0; yOffset < MAX_SCAN_HEIGHT; yOffset++) {
                BlockPos pos = new BlockPos(x, bot.getBlockPos().getY() + yOffset, z);
                BlockState block = bot.getEntityWorld().getBlockState(pos);
                if (block.isSolidBlock(bot.getEntityWorld(), pos)
                    && !block.getCollisionShape(bot.getEntityWorld(), pos).isEmpty()) {
                    blocked = true;
                    highest = Math.max(highest, pos.getY() + 1);
                } else if (yOffset <= 1 && yOffset == 1) {
                    // A clear two-block-tall body column at this sample is not a wall.
                }
            }
        }
        if (!blocked || highest < bot.getBlockPos().getY() + 2
            || target.getY() <= bot.getY() + 1.0) return Integer.MIN_VALUE;
        return highest;
    }

    private static int findGroundTopY(ServerPlayerEntity bot, BlockPos start) {
        for (int offset = 0; offset < 128; offset++) {
            BlockPos candidate = start.down(offset);
            if (candidate.getY() <= bot.getEntityWorld().getBottomY()) break;
            BlockState state = bot.getEntityWorld().getBlockState(candidate);
            if (!state.getCollisionShape(bot.getEntityWorld(), candidate).isEmpty()
                && state.isSolidBlock(bot.getEntityWorld(), candidate)) return candidate.getY() + 1;
        }
        return Integer.MIN_VALUE;
    }

    private static int findBlockSlot(ServerPlayerEntity bot) {
        PlayerInventory inventory = bot.getInventory();
        for (int slot = 0; slot < Math.min(36, inventory.size()); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (!(stack.getItem() instanceof BlockItem item)) continue;
            BlockState state = item.getBlock().getDefaultState();
            if (!state.isFullCube(bot.getEntityWorld(), bot.getBlockPos())
                || item.getBlock() == Blocks.TNT || item.getBlock() == Blocks.MAGMA_BLOCK
                || item.getBlock() == Blocks.CACTUS || item.getBlock() == Blocks.SLIME_BLOCK
                || item.getBlock() == Blocks.HONEY_BLOCK) continue;
            return slot;
        }
        return -1;
    }

    private static int findItemSlot(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            if (bot.getInventory().getStack(slot).isOf(item)) return slot;
        }
        return -1;
    }

    private static void restoreInventory(ServerPlayerEntity bot, ClimbState state) {
        if (state.swapped && state.sourceSlot >= 9 && state.sourceSlot < bot.getInventory().size()) {
            bot.getInventory().swapSlotWithHotbar(state.sourceSlot);
        }
        if (state.selectedSlot >= 0) {
            bot.getInventory().setSelectedSlot(Math.max(0, Math.min(8, state.selectedSlot)));
        }
    }

    private static boolean isCobwebbed(ServerPlayerEntity bot) {
        BlockPos feet = bot.getBlockPos();
        return bot.getEntityWorld().getBlockState(feet).isOf(Blocks.COBWEB)
            || bot.getEntityWorld().getBlockState(feet.up()).isOf(Blocks.COBWEB);
    }
}
