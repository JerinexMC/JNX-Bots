package com.jerinex.bot.bot;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.projectile.WindChargeEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Handles mining routes into enclosed opponents and offensive wind-charge vertical pursuit. */
public final class AdvancedChaseController {
    private static final Map<UUID, MiningState> MINING = new HashMap<>();
    private static final Map<UUID, ChargeState> CHARGES = new HashMap<>();

    private static final class MiningState {
        BlockPos miningPos;
        long nextRouteCheck;
    }

    private static final class ChargeState {
        UUID target;
        double startingY;
        long expiresAt;
        long cooldownUntil;
    }

    private AdvancedChaseController() {}

    /** Called when a real opponent-owned wind charge is spawned. */
    public static void onWindChargeLaunched(WindChargeEntity projectile, long tick) {
        if (projectile == null || !(projectile.getOwner() instanceof LivingEntity opponent)
            || !opponent.isAlive()) return;
        for (ServerPlayerEntity bot : BotManager.all()) {
            if (bot == null || !bot.isAlive() || bot.getEntityWorld() != opponent.getEntityWorld()
                || bot.isTeammate(opponent) || bot.getHealth() < opponent.getHealth() + 4.0f) continue;
            ChargeState state = CHARGES.computeIfAbsent(bot.getUuid(), ignored -> new ChargeState());
            if (tick < state.cooldownUntil) continue;
            state.target = opponent.getUuid();
            state.startingY = opponent.getY();
            state.expiresAt = tick + 50;
        }
    }

    /** Returns true while a mining route or vertical charge pursuit owns movement. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || target == null || !bot.isAlive() || !target.isAlive()) {
            reset(bot);
            return false;
        }

        MiningState activeMining = MINING.get(bot.getUuid());
        ChargeState charge = CHARGES.get(bot.getUuid());
        // A committed mining chase owns movement; do not interrupt it with a jump/charge.
        boolean targetNeedsMining = isMiningChaseActive(bot, target);
        if (activeMining == null && !targetNeedsMining
            && charge != null && target.getUuid().equals(charge.target)) {
            if (tick > charge.expiresAt) {
                CHARGES.remove(bot.getUuid());
            } else if (target.getY() >= charge.startingY + 3.0
                && bot.getHealth() >= target.getHealth() + 4.0f) {
                int slot = findItem(bot, Items.WIND_CHARGE);
                if (slot >= 0 && !bot.isUsingItem() && !isCobwebbed(bot)) {
                    int previous = bot.getInventory().getSelectedSlot();
                    if (slot >= 9) {
                        bot.getInventory().swapSlotWithHotbar(slot);
                        slot = previous;
                    }
                    bot.getInventory().setSelectedSlot(slot);
                    Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0,
                        target.getZ() - bot.getZ());
                    if (toward.lengthSquared() > 1.0E-5) {
                        float yaw = (float)(Math.atan2(-toward.x, toward.z) * 180.0 / Math.PI);
                        bot.setYaw(yaw);
                        bot.setHeadYaw(yaw);
                    }
                    bot.setPitch(80.0f);
                    bot.jump();
                    bot.interactionManager.interactItem(bot, bot.getEntityWorld(),
                        bot.getMainHandStack(), Hand.MAIN_HAND);
                    bot.setPitch(35.0f);
                    Vec3d forward = bot.getRotationVec(1.0f);
                    bot.setVelocity(forward.x * 0.42, bot.getVelocity().y, forward.z * 0.42);
                    charge.target = null;
                    charge.cooldownUntil = tick + 100;
                    return true;
                }
                CHARGES.remove(bot.getUuid());
            }
        }

        MiningState state = MINING.get(bot.getUuid());
        // Any solid obstruction can require a mine route: a single wall, a cave
        // ceiling, or a fully boxed opponent. Do not require six surrounding blocks,
        // and do not refuse to mine merely because the bot itself is enclosed.
        boolean needsMining = !bot.canSee(target) && bot.squaredDistanceTo(target) <= 256.0;
        if (!needsMining) {
            stopMining(bot, state);
            MINING.remove(bot.getUuid());
            return false;
        }

        if (state == null) {
            state = new MiningState();
            MINING.put(bot.getUuid(), state);
        }
        if (tick < state.nextRouteCheck && state.miningPos != null) return true;
        state.nextRouteCheck = tick + 5;

        BlockPos botPos = bot.getBlockPos();
        BlockPos targetPos = target.getBlockPos();
        BlockPos next = null;
        // If the opponent is below, first try the block directly under the bot.
        // If that cell is open, use the first real obstruction on the 3D route.
        if (targetPos.getY() < botPos.getY()) {
            BlockPos below = botPos.down();
            BlockState belowState = bot.getEntityWorld().getBlockState(below);
            if (!belowState.isAir() && !belowState.getCollisionShape(bot.getEntityWorld(), below).isEmpty()
                && isDiggable(bot.getEntityWorld(), below)) next = below;
        }
        if (next == null) next = findBodyObstruction(bot, target);
        if (next == null) next = findFirstObstruction(bot, target);
        if (next == null) {
            // Do not leave a stale MINING entry: isMiningChaseActive() would
            // otherwise report an active route forever and suppress normal AI.
            stopMining(bot, state);
            MINING.remove(bot.getUuid());
            return false;
        }

        BlockState block = bot.getEntityWorld().getBlockState(next);
        if (!selectBestTool(bot, block)) {
            stopMining(bot, state);
            MINING.remove(bot.getUuid());
            return false;
        }
        aimAt(bot, next);
        if (state.miningPos == null || !state.miningPos.equals(next)) {
            runPlayerCommand(bot, "stop");
            state.miningPos = next.toImmutable();
            runPlayerCommand(bot, "attack continuous");
        }
        return true;
    }

    /** True while either this bot is mining toward its target or its target is mining toward it. */
    public static boolean isMiningChaseActive(ServerPlayerEntity bot, LivingEntity target) {
        if (bot == null || target == null || !bot.isAlive() || !target.isAlive()) return false;
        if (MINING.containsKey(bot.getUuid())) return true;
        if (bot.getEntityWorld() != target.getEntityWorld()
            || bot.squaredDistanceTo(target) > 256.0 || bot.canSee(target)) return false;
        int botCover = countSolidNeighbors(bot.getEntityWorld(), bot.getBlockPos());
        int targetCover = countSolidNeighbors(target.getEntityWorld(), target.getBlockPos());
        return botCover >= 6 && targetCover < 6;
    }

    public static boolean isMiningActive(ServerPlayerEntity bot) {
        return bot != null && MINING.containsKey(bot.getUuid());
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        stopMining(bot, MINING.remove(bot.getUuid()));
        CHARGES.remove(bot.getUuid());
    }

    private static int countSolidNeighbors(World world, BlockPos center) {
        int count = 0;
        for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++)
            for (int z = -1; z <= 1; z++) {
                if (x == 0 && y == 0 && z == 0) continue;
                BlockPos pos = center.add(x, y, z);
                if (!world.getBlockState(pos).getCollisionShape(world, pos).isEmpty()) count++;
            }
        return count;
    }

    private static boolean isDiggable(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        String id = Registries.BLOCK.getId(state.getBlock()).getPath();
        return !state.isAir() && state.getHardness(world, pos) >= 0
            && !state.isOf(Blocks.OBSIDIAN) && !state.isOf(Blocks.CRYING_OBSIDIAN)
            && !state.isOf(Blocks.NETHER_WART_BLOCK) && !state.isOf(Blocks.WARPED_WART_BLOCK)
            && !id.endsWith("_wool") && !state.isOf(Blocks.BEDROCK)
            && !state.isOf(Blocks.END_PORTAL_FRAME);
    }

    /** Finds blocks intersecting the bot's feet/body route, not only the eye-to-eye ray. */
    private static BlockPos findBodyObstruction(ServerPlayerEntity bot, LivingEntity target) {
        World world = bot.getEntityWorld();
        Vec3d from = new Vec3d(bot.getX(), bot.getY() + 0.15, bot.getZ());
        Vec3d to = new Vec3d(target.getX(), target.getY() + 0.15, target.getZ());
        Vec3d delta = to.subtract(from);
        double length = delta.length();
        if (length < 0.75) return null;
        Vec3d direction = delta.normalize();
        for (double d = 0.45; d < length - 0.35; d += 0.18) {
            BlockPos pos = BlockPos.ofFloored(from.add(direction.multiply(d)));
            BlockState state = world.getBlockState(pos);
            if (!state.getCollisionShape(world, pos).isEmpty() && isDiggable(world, pos)) return pos;
        }
        BlockPos head = bot.getBlockPos().up();
        BlockState headState = world.getBlockState(head);
        if (!headState.getCollisionShape(world, head).isEmpty() && isDiggable(world, head)) return head;
        return null;
    }

    private static BlockPos findFirstObstruction(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d from = bot.getEyePos();
        Vec3d to = target.getEyePos();
        Vec3d delta = to.subtract(from);
        double length = delta.length();
        if (length < 0.75) return null;
        Vec3d direction = delta.normalize();
        BlockPos botPos = bot.getBlockPos();
        World world = bot.getEntityWorld();
        // Sample the full 3D route so the bot mines the actual wall/ceiling/floor
        // between the two entities instead of repeatedly attacking an empty cell.
        for (double distance = 0.65; distance < length - 0.35; distance += 0.20) {
            BlockPos candidate = BlockPos.ofFloored(from.add(direction.multiply(distance)));
            if (candidate.equals(botPos)) continue;
            BlockState state = world.getBlockState(candidate);
            if (state.getCollisionShape(world, candidate).isEmpty()) continue;
            // Skip protected/undiggable blocks instead of abandoning the route
            // at the first obstruction; a later block on the sampled path may
            // still be a valid opening.
            if (isDiggable(world, candidate)) return candidate;
        }
        return null;
    }

    private static boolean selectBestTool(ServerPlayerEntity bot, BlockState block) {
        int bestSlot = -1;
        float bestSpeed = -1.0f;
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty()) continue;
            String item = Registries.ITEM.getId(stack.getItem()).getPath();
            // Never select wind charges, food, blocks, or other random inventory items.
            boolean miningTool = item.endsWith("_pickaxe") || item.endsWith("_axe")
                || item.endsWith("_shovel") || item.endsWith("_hoe") || item.equals("shears");
            if (!miningTool) continue;
            float speed = stack.getMiningSpeedMultiplier(block);
            if (speed > bestSpeed) {
                bestSpeed = speed;
                bestSlot = slot;
            }
        }
        if (bestSlot < 0) return false;
        if (bestSlot >= 9) {
            int selected = bot.getInventory().getSelectedSlot();
            bot.getInventory().swapSlotWithHotbar(bestSlot);
            bestSlot = selected;
        }
        bot.getInventory().setSelectedSlot(bestSlot);
        return true;
    }

    private static int findItem(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++)
            if (bot.getInventory().getStack(i).isOf(item)) return i;
        return -1;
    }

    private static boolean isCobwebbed(ServerPlayerEntity bot) {
        BlockPos feet = bot.getBlockPos();
        World world = bot.getEntityWorld();
        return world.getBlockState(feet).isOf(Blocks.COBWEB)
            || world.getBlockState(feet.up()).isOf(Blocks.COBWEB)
            || world.getBlockState(BlockPos.ofFloored(bot.getEyePos())).isOf(Blocks.COBWEB);
    }

    private static void aimAt(ServerPlayerEntity bot, BlockPos pos) {
        Vec3d from = bot.getEyePos(), to = Vec3d.ofCenter(pos);
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        bot.setYaw(MathHelper.wrapDegrees((float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f));
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(MathHelper.clamp((float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI), -90.0f, 90.0f));
    }

    private static void stopMining(ServerPlayerEntity bot, MiningState state) {
        if (state != null && state.miningPos != null) {
            runPlayerCommand(bot, "stop");
            state.miningPos = null;
        }
    }

    private static void runPlayerCommand(ServerPlayerEntity bot, String action) {
        ServerWorld world = (ServerWorld) bot.getEntityWorld();
        try {
            world.getServer().getCommandManager().getDispatcher().execute(
                "player " + bot.getName().getString() + " " + action,
                world.getServer().getCommandSource());
        } catch (CommandSyntaxException ignored) {
            // Carpet is optional; ordinary AI remains available without the command.
        }
    }
}
