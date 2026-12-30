package com.jerinex.bot.bot;

import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * NN mode: a high-pressure experimental fighter that tests a water/web trap,
 * observes whether the opponent loses health, and repeats or varies the setup.
 */
public final class NnStyleController {
    private static final Map<UUID, Brain> BRAINS = new HashMap<>();

    private static final class Brain {
        UUID target;
        BlockPos waterPos;
        long webAtTick;
        long nextAttemptTick;
        long resultDeadline;
        boolean awaitingResult;
        float healthAtTestStart;
        int sideVariant;
        int successfulTests;
        int failedTests;
    }

    private NnStyleController() {}

    /** Returns true while NN owns a water-to-web sequence. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || !bot.isAlive()) return false;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuid(), ignored -> new Brain());
        if (target == null || !target.isAlive()) {
            cancel(bot, brain);
            BRAINS.remove(bot.getUuid());
            return false;
        }

        if (!target.getUuid().equals(brain.target)) {
            cancel(bot, brain);
            brain.target = target.getUuid();
            brain.healthAtTestStart = target.getHealth();
            brain.awaitingResult = false;
            brain.nextAttemptTick = tick + 5;
        }

        // Give each experiment time to affect the opponent. If it causes damage,
        // repeat the same setup; if it does not, change the placement side.
        if (brain.awaitingResult) {
            if (target.getHealth() < brain.healthAtTestStart - 0.01f) {
                brain.successfulTests++;
                brain.awaitingResult = false;
                brain.nextAttemptTick = tick + 20;
            } else if (tick >= brain.resultDeadline) {
                brain.failedTests++;
                brain.sideVariant = (brain.sideVariant + 1) % 4;
                brain.awaitingResult = false;
                brain.nextAttemptTick = tick + 50;
            }
        }

        if (brain.waterPos != null) {
            if (tick < brain.webAtTick) {
                aimAt(bot, brain.waterPos);
                return true;
            }

            World world = bot.getEntityWorld();
            aimAt(bot, brain.waterPos);
            boolean closeEnough = bot.squaredDistanceTo(target) <= 16.0;
            int webSlot = findItem(bot, Items.COBWEB);
            if (closeEnough && world.getBlockState(brain.waterPos).isOf(Blocks.WATER) && webSlot >= 0) {
                if (world.setBlockState(brain.waterPos, Blocks.COBWEB.getDefaultState(), 3)) {
                    BotPlacedBlockTracker.record(world, brain.waterPos);
                    consume(bot, webSlot, Items.COBWEB);
                    world.playSound(null, brain.waterPos, SoundEvents.BLOCK_COBWEB_PLACE,
                        SoundCategory.BLOCKS, 1.0f, 0.95f);
                } else {
                    world.setBlockState(brain.waterPos, Blocks.AIR.getDefaultState(), 3);
                }
            } else if (world.getBlockState(brain.waterPos).isOf(Blocks.WATER)) {
                world.setBlockState(brain.waterPos, Blocks.AIR.getDefaultState(), 3);
            }
            returnWaterBucket(bot);
            brain.waterPos = null;
            brain.webAtTick = -1;
            brain.healthAtTestStart = target.getHealth();
            brain.awaitingResult = true;
            brain.resultDeadline = tick + 40;
            brain.nextAttemptTick = brain.resultDeadline;
            return true;
        }

        if (tick < brain.nextAttemptTick || bot.squaredDistanceTo(target) > 9.0) return false;
        int waterSlot = findItem(bot, Items.WATER_BUCKET);
        int webSlot = findItem(bot, Items.COBWEB);
        if (waterSlot < 0 || webSlot < 0) return false;

        BlockPos web = findNearbyCobweb(bot, target);
        if (web == null) return false;
        BlockPos water = findWaterCell(bot, web, brain.sideVariant);
        if (water == null) return false;

        World world = bot.getEntityWorld();
        if (!world.setBlockState(water, Blocks.WATER.getDefaultState(), 3)) return false;
        consumeAndEmptyBucket(bot, waterSlot);
        world.playSound(null, water, SoundEvents.ITEM_BUCKET_EMPTY, SoundCategory.BLOCKS, 1.0f, 1.0f);
        brain.waterPos = water.toImmutable();
        brain.webAtTick = tick + 6 + ThreadLocalRandom.current().nextInt(10); // 6–15 ticks
        brain.healthAtTestStart = target.getHealth();
        aimAt(bot, water);
        return true;
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        Brain brain = BRAINS.remove(bot.getUuid());
        if (brain != null) cancel(bot, brain);
    }

    private static void cancel(ServerPlayerEntity bot, Brain brain) {
        if (brain.waterPos == null) return;
        World world = bot.getEntityWorld();
        if (world.getBlockState(brain.waterPos).isOf(Blocks.WATER)) {
            world.setBlockState(brain.waterPos, Blocks.AIR.getDefaultState(), 3);
        }
        returnWaterBucket(bot);
        brain.waterPos = null;
    }

    private static BlockPos findNearbyCobweb(ServerPlayerEntity bot, LivingEntity target) {
        BlockPos center = target.getBlockPos();
        World world = bot.getEntityWorld();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -1; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos pos = center.add(dx, dy, dz);
                    if (!world.getBlockState(pos).isOf(Blocks.COBWEB)) continue;
                    double distance = bot.squaredDistanceTo(Vec3d.ofCenter(pos));
                    if (distance <= 9.0 && distance < bestDistance) {
                        best = pos.toImmutable();
                        bestDistance = distance;
                    }
                }
            }
        }
        return best;
    }

    private static BlockPos findWaterCell(ServerPlayerEntity bot, BlockPos web, int variant) {
        World world = bot.getEntityWorld();
        int[][] dirs = {{1,0},{0,1},{-1,0},{0,-1}};
        for (int offset = 0; offset < dirs.length; offset++) {
            int[] dir = dirs[(offset + variant) % dirs.length];
            BlockPos candidate = web.add(dir[0], 0, dir[1]);
            if (!world.getBlockState(candidate).isAir()) continue;
            if (!world.getBlockState(candidate.down()).getCollisionShape(world, candidate.down()).isEmpty()
                && bot.squaredDistanceTo(Vec3d.ofCenter(candidate)) <= 9.0) return candidate.toImmutable();
        }
        return null;
    }

    private static int findItem(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int slot = 0; slot < bot.getInventory().size(); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (!stack.isEmpty() && stack.isOf(item)) return slot;
        }
        return -1;
    }

    private static void consume(ServerPlayerEntity bot, int slot, net.minecraft.item.Item item) {
        ItemStack stack = bot.getInventory().getStack(slot);
        if (stack.isEmpty() || !stack.isOf(item)) return;
        stack.decrement(1);
        if (stack.isEmpty()) bot.getInventory().setStack(slot, ItemStack.EMPTY);
        bot.getInventory().markDirty();
    }

    private static void consumeAndEmptyBucket(ServerPlayerEntity bot, int slot) {
        ItemStack stack = bot.getInventory().getStack(slot);
        if (stack.isEmpty() || !stack.isOf(Items.WATER_BUCKET)) return;
        stack.decrement(1);
        if (stack.isEmpty()) bot.getInventory().setStack(slot, Items.BUCKET.getDefaultStack());
        else bot.getInventory().insertStack(Items.BUCKET.getDefaultStack());
        bot.getInventory().markDirty();
    }

    private static void returnWaterBucket(ServerPlayerEntity bot) {
        int empty = findItem(bot, Items.BUCKET);
        if (empty >= 0) {
            bot.getInventory().setStack(empty, Items.WATER_BUCKET.getDefaultStack());
        } else {
            bot.getInventory().insertStack(Items.WATER_BUCKET.getDefaultStack());
        }
        bot.getInventory().markDirty();
    }

    private static void aimAt(ServerPlayerEntity bot, BlockPos pos) {
        Vec3d delta = Vec3d.ofCenter(pos).subtract(bot.getEyePos());
        double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        float yaw = (float) (Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(delta.y, horizontal));
        bot.setYaw(MathHelper.wrapDegrees(yaw));
        bot.setHeadYaw(MathHelper.wrapDegrees(yaw));
        bot.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
    }
}
