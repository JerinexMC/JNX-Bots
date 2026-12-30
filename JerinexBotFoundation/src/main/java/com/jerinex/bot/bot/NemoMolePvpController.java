package com.jerinex.bot.bot;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** Close-range first Mole PvP test: Head Hitter box. */
public final class NemoMolePvpController {
    private static final Map<UUID, State> STATES = new HashMap<>();
    private static final Random RANDOM = new Random();
    private NemoMolePvpController() {}

    private enum Retry { WEB, PLATE, MOLE }
    private static final class State {
        UUID target;
        long nextWeb, nextPlate, retryTick, nextDig;
        BlockPos retryPos;
        Retry retry;
        int digStep;
    }

    /** Runs only in detected Mole Mode and at three blocks or closer. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || target == null || !target.isAlive()
            || !MoleModeController.isActive(bot) || bot.squaredDistanceTo(target) > 9.0) {
            if (bot != null) STATES.remove(bot.getUuid());
            return false;
        }
        State s = STATES.computeIfAbsent(bot.getUuid(), k -> new State());
        if (!target.getUuid().equals(s.target)) {
            s.target = target.getUuid();
            s.nextWeb = s.nextPlate = s.nextDig = tick;
            s.retryPos = null; s.retry = null; s.digStep = 0;
        }

        if (s.retryPos != null && tick >= s.retryTick) {
            BlockState obstruction = bot.getEntityWorld().getBlockState(s.retryPos);
            if ((isLeverOrButton(obstruction) || obstruction.isOf(Blocks.WATER))
                && visible(bot, s.retryPos)) {
                // The water-clear window expires here; clear the temporary source
                // before retrying the originally intended placement.
                bot.getEntityWorld().setBlockState(s.retryPos, Blocks.AIR.getDefaultState(), 3);
                if (s.retry == Retry.WEB) place(bot, s.retryPos, Blocks.COBWEB);
                else if (s.retry == Retry.PLATE) placePlate(bot, s.retryPos);
                else placeMole(bot, s.retryPos);
            }
            s.retryPos = null; s.retry = null;
        }

        BlockPos feet = target.getBlockPos();
        BlockPos head = BlockPos.ofFloored(target.getEyePos());
        BlockPos plate = feet;
        boolean headWebbed = bot.getEntityWorld().getBlockState(head).isOf(Blocks.COBWEB)
            || bot.getEntityWorld().getBlockState(feet.up()).isOf(Blocks.COBWEB);

        // Refresh head web every 2–5 ticks. Lever/button obstruction gets a
        // delayed water-clear window; unrelated blocks/cobweb crosshair cancel.
        if (tick >= s.nextWeb && !headWebbed && near(bot, head) && visible(bot, head)) {
            BlockState atHead = bot.getEntityWorld().getBlockState(head);
            if (isLeverOrButton(atHead)) scheduleWaterRetry(bot, s, head, Retry.WEB, tick);
            else if (atHead.isAir() && !crosshairInterrupted(bot, head)) place(bot, head, Blocks.COBWEB);
            s.nextWeb = tick + 2 + RANDOM.nextInt(4);
        }

        headWebbed = bot.getEntityWorld().getBlockState(head).isOf(Blocks.COBWEB)
            || bot.getEntityWorld().getBlockState(feet.up()).isOf(Blocks.COBWEB);
        if (headWebbed && tick >= s.nextPlate && near(bot, plate) && visible(bot, plate)) {
            BlockState atPlate = bot.getEntityWorld().getBlockState(plate);
            if (isLeverOrButton(atPlate)) scheduleWaterRetry(bot, s, plate, Retry.PLATE, tick);
            else if (atPlate.isAir() && !crosshairInterrupted(bot, plate)) placePlate(bot, plate);
            s.nextPlate = tick + 5;
        }

        // Break the opponent's floor only when they are on the bot's Y level.
        if (headWebbed && bot.getBlockPos().getY() == feet.getY() && tick % 5 == 0
            && near(bot, feet.down()) && visible(bot, feet.down())) {
            bot.getEntityWorld().breakBlock(feet.down(), true, bot);
        }

        // Two discrete tunnel steps, never continuous mining: overhead Mole
        // block, then one block beneath the bot. The next step waits for a tick.
        if (headWebbed && tick >= s.nextDig && s.digStep < 2) {
            BlockPos overhead = bot.getBlockPos().up(2);
            BlockPos under = bot.getBlockPos().down();
            if (s.digStep == 0 && bot.getEntityWorld().getBlockState(overhead).isAir()
                && near(bot, overhead) && visible(bot, overhead) && !crosshairInterrupted(bot, overhead)) {
                if (placeMole(bot, overhead)) { s.digStep = 1; s.nextDig = tick + 2; }
            } else if (s.digStep == 1 && !bot.getEntityWorld().getBlockState(under).isAir()
                && near(bot, under) && visible(bot, under) && !crosshairInterrupted(bot, under)) {
                bot.getEntityWorld().breakBlock(under, true, bot);
                s.digStep = 2; s.nextDig = tick + 2;
            }
        }
        return true;
    }

    private static boolean near(ServerPlayerEntity bot, BlockPos pos) {
        return bot.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos)) <= 9.0;
    }
    private static boolean visible(ServerPlayerEntity bot, BlockPos pos) {
        var hit = bot.getEntityWorld().raycast(new RaycastContext(bot.getEyePos(), Vec3d.ofCenter(pos),
            RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, bot));
        return hit.getType() == HitResult.Type.MISS
            || (hit instanceof BlockHitResult b && b.getBlockPos().equals(pos));
    }
    private static boolean crosshairInterrupted(ServerPlayerEntity bot, BlockPos intended) {
        HitResult hit = bot.raycast(3.0, 1.0f, false);
        if (!(hit instanceof BlockHitResult b) || hit.getType() != HitResult.Type.BLOCK) return false;
        if (b.getBlockPos().equals(intended)) return false;
        BlockState state = bot.getEntityWorld().getBlockState(b.getBlockPos());
        return isLeverOrButton(state) || state.isOf(Blocks.COBWEB);
    }
    private static void scheduleWaterRetry(ServerPlayerEntity bot, State s, BlockPos pos, Retry retry, long tick) {
        if (!isLeverOrButton(bot.getEntityWorld().getBlockState(pos)) || !visible(bot, pos)) return;
        s.retryPos = pos; s.retry = retry; s.retryTick = tick + 3 + RANDOM.nextInt(3);
        bot.getEntityWorld().setBlockState(pos, Blocks.WATER.getDefaultState(), 3);
    }
    private static boolean place(ServerPlayerEntity bot, BlockPos pos, Block block) {
        if (!bot.getEntityWorld().getBlockState(pos).isAir()) return false;
        int slot = find(bot, block);
        if (slot < 0 || !bot.getEntityWorld().setBlockState(pos, block.getDefaultState(), 3)) return false;
        bot.getInventory().getStack(slot).decrement(1); bot.getInventory().markDirty(); return true;
    }
    private static boolean placePlate(ServerPlayerEntity bot, BlockPos pos) {
        if (!bot.getEntityWorld().getBlockState(pos).isAir()) return false;
        for (int i=0;i<bot.getInventory().size();i++) {
            ItemStack stack=bot.getInventory().getStack(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item)
                || !Registries.BLOCK.getId(item.getBlock()).getPath().endsWith("_pressure_plate")) continue;
            if (bot.getEntityWorld().setBlockState(pos,item.getBlock().getDefaultState(),3)) {
                stack.decrement(1); bot.getInventory().markDirty(); return true;
            }
        }
        return false;
    }
    private static boolean placeMole(ServerPlayerEntity bot, BlockPos pos) {
        if (!bot.getEntityWorld().getBlockState(pos).isAir()) return false;
        for (int i=0;i<bot.getInventory().size();i++) {
            ItemStack stack=bot.getInventory().getStack(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item)) continue;
            String id=Registries.BLOCK.getId(item.getBlock()).getPath();
            if (!(id.endsWith("_wool") || id.equals("obsidian") || id.equals("crying_obsidian")
                || id.equals("nether_wart_block") || id.equals("warped_wart_block"))) continue;
            if (bot.getEntityWorld().setBlockState(pos,item.getBlock().getDefaultState(),3)) {
                stack.decrement(1); bot.getInventory().markDirty(); return true;
            }
        }
        return false;
    }
    private static int find(ServerPlayerEntity bot, Block block) {
        for(int i=0;i<bot.getInventory().size();i++) {
            ItemStack stack=bot.getInventory().getStack(i);
            if(stack.getItem() instanceof BlockItem item && item.getBlock()==block) return i;
        }
        return -1;
    }
    private static boolean isLeverOrButton(BlockState state) {
        String id=Registries.BLOCK.getId(state.getBlock()).getPath();
        return id.equals("lever") || id.endsWith("_lever") || id.endsWith("_button");
    }
}
