package com.jerinex.bot.bot;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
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
        if (state.eating) {
            if (bot.isUsingItem() && !bot.getActiveItem().isEmpty()
                && isFoodItem(bot.getActiveItem())) return true;
            restoreFoodSlot(bot, state);
            state.eating = false;
        }
        if ((bot.getHealth() <= 8.0f || bot.getHungerManager().getFoodLevel() <= 16)
            && startFoodUse(bot, state)) return true;
        boolean visible = distance <= ACTIVATION_RANGE && bot.canSee(target);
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

        // Mole movement is mostly stationary. Only make a tiny retreat when
        // the opponent crowds inside two blocks; stop once that small gap is restored.
        boolean acceptCloseRange = state.closeRangeSince >= 0L
            && tick - state.closeRangeSince >= 40L;
        if (!acceptCloseRange && distance < 2.0) {
            Vec3d away = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
            if (away.lengthSquared() > 0.0001) {
                away = away.normalize().multiply(0.035);
                bot.setVelocity(away.x, bot.getVelocity().y, away.z);
            }
        } else {
            haltHorizontal(bot);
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
