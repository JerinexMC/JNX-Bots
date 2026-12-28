package com.jerinex.bot.bot;

import com.jerinex.bot.bot.BotPlacedBlockTracker;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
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
        int shieldBreakTicks;
        int eatPreviousSlot = -1;
        int eatSourceSlot = -1;
        boolean eatSwapped;
        boolean eating;
        long lastHeadwebTick = -100L;
        long lastLeverTick = -100L;
        int molePhase;
        BlockPos opponentWebPos;
        BlockPos selfWaterPos;
        long selfWaterFinishTick = -1L;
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

        // Finish the one-tick self-water response before resuming Mole behavior.
        if (state.selfWaterPos != null && tick >= state.selfWaterFinishTick) {
            if (world.getBlockState(state.selfWaterPos).isOf(Blocks.WATER)) {
                world.setBlockState(state.selfWaterPos, Blocks.AIR.getDefaultState(), 3);
                world.playSound(null, state.selfWaterPos, SoundEvents.ITEM_BUCKET_EMPTY,
                    SoundCategory.BLOCKS, 1.0f, 1.0f);
                if (world.getBlockState(state.selfWaterPos).isAir()) {
                    if (world.setBlockState(state.selfWaterPos, Blocks.COBWEB.getDefaultState(), 3)) {
                        BotPlacedBlockTracker.record(world, state.selfWaterPos);
                    }
                    world.playSound(null, state.selfWaterPos, SoundEvents.BLOCK_COBWEB_PLACE,
                        SoundCategory.BLOCKS, 1.0f, 1.0f);
                }
            }
            state.selfWaterPos = null;
            state.selfWaterFinishTick = -1L;
        }

        if (state.eating) {
            if (bot.isUsingItem() && !bot.getActiveItem().isEmpty()
                && isFoodItem(bot.getActiveItem())) return true;
            restoreFoodSlot(bot, state);
            state.eating = false;
        }
        boolean opponentHasHealthAdvantage = target.getHealth() >= bot.getHealth();
        if (!opponentHasHealthAdvantage
            && (bot.getHealth() <= 8.0f || bot.getHungerManager().getFoodLevel() <= 16)
            && startFoodUse(bot, state)) return true;

        // If the opponent is equal or healthier, protect the bot's own head
        // with a one-tick water pulse followed by a cobweb instead of eating.
        if (opponentHasHealthAdvantage && state.selfWaterPos == null
            && bot.getHealth() <= 10.0f && tick % 10L == 0L
            && world.getBlockState(bot.getBlockPos().up()).isAir()
            && hasItem(bot, Items.WATER_BUCKET)) {
            BlockPos selfHead = bot.getBlockPos().up();
            if (!world.setBlockState(selfHead, Blocks.WATER.getDefaultState(), 3)) return false;
            BotPlacedBlockTracker.record(world, selfHead);
            world.playSound(null, selfHead, SoundEvents.ITEM_BUCKET_EMPTY,
                SoundCategory.BLOCKS, 1.0f, 1.0f);
            consumeOne(bot, Items.WATER_BUCKET);
            bot.getInventory().insertStack(new ItemStack(Items.BUCKET));
            state.selfWaterPos = selfHead.toImmutable();
            state.selfWaterFinishTick = tick + 1L;
            return true;
        }
        boolean visible = distance <= 12.0 && bot.canSee(target);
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

        // Mole closes the gap until it reaches headweb range (3 blocks).
        // Inside 3 blocks it becomes mostly stationary; only a tiny retreat
        // is allowed when the opponent is closer than 2 blocks.
        boolean acceptCloseRange = state.closeRangeSince >= 0L
            && tick - state.closeRangeSince >= 40L;
        if (distance > 3.0) {
            Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
            if (toward.lengthSquared() > 0.0001) {
                toward = toward.normalize().multiply(0.20);
                bot.setVelocity(toward.x, bot.getVelocity().y, toward.z);
            }
            bot.setSprinting(false);
        } else if (!acceptCloseRange && distance < 2.0) {
            Vec3d away = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
            if (away.lengthSquared() > 0.0001) {
                away = away.normalize().multiply(0.035);
                bot.setVelocity(away.x, bot.getVelocity().y, away.z);
            }
        } else {
            haltHorizontal(bot);
        }

        // First Mole objective: headweb the opponent at 3 blocks or nearer.
        // Require visibility and a clear head cell; never place through a wall,
        // ground obstruction, or an obstructed view.
        BlockPos targetFeetForWeb = target.getBlockPos();
        BlockPos targetHead = targetFeetForWeb.up();
        boolean targetAlreadyHeadwebbed = world.getBlockState(targetHead).isOf(Blocks.COBWEB)
            || world.getBlockState(BlockPos.ofFloored(target.getEyePos())).isOf(Blocks.COBWEB);
        if (distance <= 3.0 && !targetAlreadyHeadwebbed && tick - state.lastHeadwebTick >= 1
            && bot.canSee(target) && isLookingAtTarget(bot, target, 30.0f)
            && world.getBlockState(targetHead).isAir() && hasCobweb(bot)) {
            int webSlot = findItemSlot(bot, Items.COBWEB);
            if (webSlot >= 0) {
                selectSlot(bot, webSlot);
                if (world.setBlockState(targetHead, Blocks.COBWEB.getDefaultState(), 3)) {
                    BotPlacedBlockTracker.record(world, targetHead);
                    bot.getInventory().getStack(bot.getInventory().getSelectedSlot()).decrement(1);
                    world.playSound(null, targetHead, SoundEvents.BLOCK_COBWEB_PLACE,
                        SoundCategory.BLOCKS, 1.0f, 1.0f);
                    state.lastHeadwebTick = tick;
                    state.opponentWebPos = targetHead.toImmutable();
                    state.molePhase = 1;
                }
            }
        }

        // While the opponent is headwebbed, keep the bot sneaking and refresh
        // an exposed headweb every 1-3 ticks. This also keeps normal PvP
        // techniques suppressed until the web breaks.
        if (targetAlreadyHeadwebbed || state.molePhase >= 1) {
            bot.setSneaking(true);
            if (world.getBlockState(targetHead).isAir() && distance <= 3.0
                && tick - state.lastHeadwebTick >= 1 + (tick % 3)
                && bot.canSee(target) && isLookingAtTarget(bot, target, 25.0f)
                && hasCobweb(bot)) {
                int webSlot = findItemSlot(bot, Items.COBWEB);
                if (webSlot >= 0) {
                    selectSlot(bot, webSlot);
                    if (world.setBlockState(targetHead, Blocks.COBWEB.getDefaultState(), 3)) {
                        BotPlacedBlockTracker.record(world, targetHead);
                        bot.getInventory().getStack(bot.getInventory().getSelectedSlot()).decrement(1);
                        world.playSound(null, targetHead, SoundEvents.BLOCK_COBWEB_PLACE,
                            SoundCategory.BLOCKS, 1.0f, 1.0f);
                        state.lastHeadwebTick = tick;
                    }
                }
            }
            if (!world.getBlockState(targetHead).isOf(Blocks.COBWEB)) {
                state.molePhase = 0;
                state.opponentWebPos = null;
                bot.setSneaking(false);
            }
        }

        // If the opponent stands on a pressure plate while below the bot,
        // Mole mode always sneaks.
        BlockPos targetFeet = target.getBlockPos();
        String blockBelowTarget = Registries.BLOCK.getId(world.getBlockState(targetFeet.down()).getBlock()).getPath();
        bot.setSneaking(target.getY() > bot.getY() && blockBelowTarget.endsWith("pressure_plate"));

        if (distance > ATTACK_RANGE || !bot.canSee(target) || blockedByWebOrLever(bot, target, world)) {
            return true;
        }

        // Keep shield breaking available in Mole mode without enabling the
        // ordinary PvP technique stack: swap to an axe and hit the blocking target.
        if (target.isBlocking() && distance <= 3.0 && hasAxe(bot)) {
            equipBestAxe(bot);
            if (bot.getAttackCooldownProgress(0.5f) >= 0.90f) {
                attack(bot, target);
                state.shieldBreakTicks = 20;
            }
            return true;
        }
        if (state.shieldBreakTicks > 0 && --state.shieldBreakTicks == 0) equipBestSword(bot);

        boolean targetHeadWebbed = world.getBlockState(targetFeet.up()).isOf(Blocks.COBWEB);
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

    private static boolean hasItem(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        return findItemSlot(bot, item) >= 0;
    }

    private static void consumeOne(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        int slot = findItemSlot(bot, item);
        if (slot >= 0) bot.getInventory().getStack(slot).decrement(1);
    }

    private static boolean hasCobweb(ServerPlayerEntity bot) {
        return findItemSlot(bot, Items.COBWEB) >= 0;
    }

    private static int findItemSlot(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            if (bot.getInventory().getStack(slot).isOf(item)) return slot;
        }
        return -1;
    }

    private static void selectSlot(ServerPlayerEntity bot, int slot) {
        if (slot < 9) {
            bot.getInventory().setSelectedSlot(slot);
        } else {
            int selected = bot.getInventory().getSelectedSlot();
            bot.getInventory().swapSlotWithHotbar(slot);
            bot.getInventory().setSelectedSlot(selected);
        }
    }

    private static boolean isLookingAtTarget(ServerPlayerEntity bot, LivingEntity target, float maxAngle) {
        Vec3d look = bot.getRotationVec(1.0f).normalize();
        Vec3d toTarget = target.getEyePos().subtract(bot.getEyePos()).normalize();
        double dot = MathHelper.clamp(look.dotProduct(toTarget), -1.0, 1.0);
        return Math.toDegrees(Math.acos(dot)) <= maxAngle;
    }

    private static boolean startFoodUse(ServerPlayerEntity bot, State state) {
        var inventory = bot.getInventory();
        int foodSlot = -1;
        for (int slot = 0; slot < Math.min(36, inventory.size()); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (!stack.isEmpty() && isFoodItem(stack)) { foodSlot = slot; break; }
        }
        if (foodSlot < 0) return false;
        int previous = inventory.getSelectedSlot();
        int source = foodSlot;
        boolean swapped = foodSlot >= 9;
        if (swapped) { inventory.swapSlotWithHotbar(foodSlot); foodSlot = previous; }
        inventory.setSelectedSlot(foodSlot);
        var result = bot.interactionManager.interactItem(bot, bot.getEntityWorld(), inventory.getStack(foodSlot), Hand.MAIN_HAND);
        if (!result.isAccepted()) {
            if (swapped) inventory.swapSlotWithHotbar(source);
            inventory.setSelectedSlot(previous);
            return false;
        }
        state.eatPreviousSlot = previous;
        state.eatSourceSlot = source;
        state.eatSwapped = swapped;
        state.eating = true;
        return true;
    }

    private static void restoreFoodSlot(ServerPlayerEntity bot, State state) {
        if (state.eatSwapped && state.eatSourceSlot >= 9 && state.eatSourceSlot < bot.getInventory().size())
            bot.getInventory().swapSlotWithHotbar(state.eatSourceSlot);
        if (state.eatPreviousSlot >= 0) bot.getInventory().setSelectedSlot(state.eatPreviousSlot);
        state.eatPreviousSlot = -1;
        state.eatSourceSlot = -1;
        state.eatSwapped = false;
    }

    private static boolean isFoodItem(ItemStack stack) {
        return !stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).getPath().matches(
            ".*(apple|bread|carrot|potato|beef|porkchop|chicken|mutton|rabbit|cod|salmon|stew|cookie|melon|berries|chorus_fruit|dried_kelp|honey_bottle|rotten_flesh|spider_eye|pufferfish|tropical_fish|suspicious_stew).*");
    }

    private static boolean hasAxe(ServerPlayerEntity bot) {
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (!stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).getPath().endsWith("_axe")) return true;
        }
        return false;
    }

    private static void equipBestAxe(ServerPlayerEntity bot) {
        var inventory = bot.getInventory();
        for (int slot = 0; slot < Math.min(36, inventory.size()); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (!stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).getPath().endsWith("_axe")) {
                int selected = inventory.getSelectedSlot();
                if (slot >= 9) { inventory.swapSlotWithHotbar(slot); inventory.setSelectedSlot(selected); }
                else inventory.setSelectedSlot(slot);
                return;
            }
        }
    }

    private static void equipBestSword(ServerPlayerEntity bot) {
        var inventory = bot.getInventory();
        for (int slot = 0; slot < Math.min(36, inventory.size()); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (!stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).getPath().endsWith("_sword")) {
                int selected = inventory.getSelectedSlot();
                if (slot >= 9) { inventory.swapSlotWithHotbar(slot); inventory.setSelectedSlot(selected); }
                else inventory.setSelectedSlot(slot);
                return;
            }
        }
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
                    if (world.getBlockState(feet.add(x, y, z)).isOf(Blocks.COBWEB)) return true;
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
        int minX = MathHelper.floor(touch.minX);
        int maxX = MathHelper.floor(touch.maxX);
        int minY = MathHelper.floor(body.minY + 0.05);
        int maxY = MathHelper.floor(body.maxY - 0.05);
        int minZ = MathHelper.floor(touch.minZ);
        int maxZ = MathHelper.floor(touch.maxZ);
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
        int minX = MathHelper.floor(touch.minX);
        int maxX = MathHelper.floor(touch.maxX);
        int minY = MathHelper.floor(touch.minY - 0.08);
        int maxY = MathHelper.floor(touch.maxY);
        int minZ = MathHelper.floor(touch.minZ);
        int maxZ = MathHelper.floor(touch.maxZ);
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
        int minX = MathHelper.floor(touch.minX);
        int maxX = MathHelper.floor(touch.maxX);
        int minY = MathHelper.floor(touch.minY - 0.08);
        int maxY = MathHelper.floor(touch.maxY);
        int minZ = MathHelper.floor(touch.minZ);
        int maxZ = MathHelper.floor(touch.maxZ);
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
