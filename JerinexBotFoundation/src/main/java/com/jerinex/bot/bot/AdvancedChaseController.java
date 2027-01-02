package com.jerinex.bot.bot;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.projectile.WindChargeEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.BlockItem;
import net.minecraft.entity.player.PlayerInventory;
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
        BlockPos lastBridgePos;
        long nextRouteCheck;
        long lastBridgeTick;
        long upwardJumpTick = -1L;
        UUID target;
        BlockPos waterCrawlSource;
        int waterBucketSlot = -1;
        boolean waterCrawlActive;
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

        // Prefer a short lateral route around tree trunks before committing to a
        // mining tunnel, mountain tower, or block-chase jump. Logs are obstacles,
        // not automatic mining targets when there is room to walk around them.
        if (tryAvoidTreeObstruction(bot, target)) {
            MiningState interrupted = MINING.remove(bot.getUuid());
            cleanupSelfWaterCrawl(bot, interrupted);
            stopMining(bot, interrupted);
            return true;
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
            cleanupSelfWaterCrawl(bot, state);
            stopMining(bot, state);
            MINING.remove(bot.getUuid());
            return false;
        }

        if (state == null || !target.getUuid().equals(state.target)) {
            state = new MiningState();
            state.target = target.getUuid();
            MINING.put(bot.getUuid(), state);
        }
        // Head/feet cobwebs take priority over the tunnel route and must be cut
        // immediately with a sword, even during the route-rescan cooldown.
        if (findCobwebOnBot(bot) != null) state.nextRouteCheck = tick;
        if (tick < state.nextRouteCheck && state.miningPos != null) {
            moveAlongMiningRoute(bot, target, state);
            return true;
        }
        state.nextRouteCheck = tick + 3;

        // Do not create a stationary water source to crawl through low ceilings.
        // That source can keep the bot's swim state active after the route changes
        // and make it circle the placed water instead of resuming combat.
        if (state.waterCrawlActive) cleanupSelfWaterCrawl(bot, state);

        if (target.getY() > bot.getY() + 1.4) {
            if (state.upwardJumpTick < 0L && bot.isOnGround()
                && !isDiggable(bot.getEntityWorld(), bot.getBlockPos().up(2))) {
                bot.jump();
                state.upwardJumpTick = tick;
            } else if (state.upwardJumpTick >= 0L && tick - state.upwardJumpTick >= 2
                && bot.getVelocity().y < -0.02) {
                bot.setPitch(85.0f);
                tryPlaceUnderSelf(bot);
                state.upwardJumpTick = -1L;
            }
        } else {
            state.upwardJumpTick = -1L;
        }
        BlockPos headWeb = findCobwebOnBot(bot);
        BlockPos next = headWeb != null ? headWeb : findNextRouteBlock(bot, target);
        if (next == null) {
            // If the route is vertically uphill and the immediate stair cell is
            // clear, build one supported step and jump onto it before mining on.
            if (target.getY() > bot.getY() + 1.4 && tryBuildUpStep(bot, target, state, tick)) {
                stopMining(bot, state);
                return true;
            }
            // A clear immediate cell is not a reason to freeze. Walk the open
            // corridor toward the target and rescan; if a new obstruction enters
            // the feet/head lane, the next scan will start mining it.
            stopMining(bot, state);
            moveAlongMiningRoute(bot, target, state);
            return true;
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
        // Mining and movement must happen together: once the selected block
        // breaks, the bot should already be pressing into the newly opened lane.
        moveAlongMiningRoute(bot, target, state);
        return true;
    }

    /**
     * Steps around a tree trunk that intersects the immediate pursuit lane.
     * Only blocks tagged as logs/leaves are considered, and the bot must have
     * a collision-free, supported side step. If both sides are blocked, normal
     * mining/climbing logic remains available as a fallback.
     */
    private static boolean tryAvoidTreeObstruction(ServerPlayerEntity bot, LivingEntity target) {
        if (bot.isUsingItem() || bot.isTouchingWater() || bot.isInLava()
            || bot.hasVehicle() || isCobwebbed(bot)
            || bot.squaredDistanceTo(target) < 10.0 || bot.squaredDistanceTo(target) > 225.0) {
            return false;
        }

        World world = bot.getEntityWorld();
        Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0,
            target.getZ() - bot.getZ());
        if (toward.lengthSquared() < 1.0E-5) return false;
        toward = toward.normalize();

        boolean treeInLane = false;
        BlockPos feet = bot.getBlockPos();
        for (double distance : new double[] {0.75, 1.15, 1.55, 1.95, 2.35}) {
            int x = MathHelper.floor(bot.getX() + toward.x * distance);
            int z = MathHelper.floor(bot.getZ() + toward.z * distance);
            for (int yOffset = 0; yOffset <= 2; yOffset++) {
                BlockPos pos = new BlockPos(x, feet.getY() + yOffset, z);
                BlockState block = world.getBlockState(pos);
                if ((block.isIn(BlockTags.LOGS) || block.isIn(BlockTags.LEAVES))
                    && !block.getCollisionShape(world, pos).isEmpty()) {
                    treeInLane = true;
                    break;
                }
            }
            if (treeInLane) break;
        }
        if (!treeInLane) return false;

        Vec3d side = new Vec3d(-toward.z, 0.0, toward.x);
        Vec3d best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int sign : new int[] {-1, 1}) {
            Vec3d candidate = toward.multiply(0.10).add(side.multiply(0.23 * sign));
            if (!hasClearTreeAvoidStep(bot, candidate)) continue;
            double nextX = bot.getX() + candidate.x * 3.0;
            double nextZ = bot.getZ() + candidate.z * 3.0;
            double dx = target.getX() - nextX;
            double dz = target.getZ() - nextZ;
            double score = dx * dx + dz * dz;
            if (score < bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        if (best == null) return false;

        float yaw = (float)(Math.atan2(-toward.x, toward.z) * 180.0 / Math.PI);
        bot.setYaw(yaw);
        bot.setHeadYaw(yaw);
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(true);
        Vec3d velocity = bot.getVelocity();
        bot.setVelocity(best.x, velocity.y, best.z);
        return true;
    }

    private static boolean hasClearTreeAvoidStep(ServerPlayerEntity bot, Vec3d movement) {
        World world = bot.getEntityWorld();
        BlockPos feet = bot.getBlockPos();
        for (double scale : new double[] {0.75, 1.20, 1.75}) {
            int x = MathHelper.floor(bot.getX() + movement.x * scale);
            int z = MathHelper.floor(bot.getZ() + movement.z * scale);
            for (int yOffset = 0; yOffset <= 1; yOffset++) {
                BlockPos pos = new BlockPos(x, feet.getY() + yOffset, z);
                if (!world.getBlockState(pos).getCollisionShape(world, pos).isEmpty()) return false;
            }
            if (bot.isOnGround()) {
                BlockPos support = new BlockPos(x, feet.getY() - 1, z);
                if (world.getBlockState(support).getCollisionShape(world, support).isEmpty()) return false;
            }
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
        MiningState state = MINING.remove(bot.getUuid());
        cleanupSelfWaterCrawl(bot, state);
        stopMining(bot, state);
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
        return !state.isAir() && !state.getCollisionShape(world, pos).isEmpty()
            && state.getHardness(world, pos) >= 0
            && !state.isOf(Blocks.OBSIDIAN) && !state.isOf(Blocks.CRYING_OBSIDIAN)
            && !state.isOf(Blocks.NETHER_WART_BLOCK) && !state.isOf(Blocks.WARPED_WART_BLOCK)
            && !id.endsWith("_wool") && !state.isOf(Blocks.BEDROCK)
            && !state.isOf(Blocks.END_PORTAL_FRAME);
    }

    /**
     * Mine-chase route order:
     * 1) align Y first (floor directly below when target is lower; head/ceiling
     *    clearance when target is higher),
     * 2) then tunnel horizontally along one cardinal axis at a time,
     *    clearing only the feet and head cells directly in front.
     * This avoids the old eye-to-eye diagonal ray that selected awkward corner
     * blocks and left nearer body-height obstructions untouched.
     */
    private static BlockPos findNextRouteBlock(ServerPlayerEntity bot, LivingEntity target) {
        World world = bot.getEntityWorld();
        BlockPos feet = bot.getBlockPos();
        BlockPos targetPos = target.getBlockPos();
        int yDelta = targetPos.getY() - feet.getY();

        if (yDelta <= -2) {
            BlockPos floor = feet.down();
            if (isDiggable(world, floor)) return floor;
            BlockPos stair = horizontalStep(feet, target).down();
            if (isDiggable(world, stair)) return stair;
            BlockPos stairHead = stair.up();
            if (isDiggable(world, stairHead)) return stairHead;
            return null;
        }

        if (yDelta >= 2) {
            BlockPos ceiling = feet.up(2);
            if (isDiggable(world, ceiling)) return ceiling;
            BlockPos upperFront = horizontalStep(feet, target).up();
            if (isDiggable(world, upperFront)) return upperFront;
            BlockPos upperHead = upperFront.up();
            if (isDiggable(world, upperHead)) return upperHead;
            return null;
        }

        // Stay on the bot's current Y level and inspect the two cells that
        // actually intersect its body: feet first, then head.
        BlockPos step = horizontalStep(feet, target);
        BlockPos feetBlock = step;
        if (isDiggable(world, feetBlock)) return feetBlock;
        BlockPos headBlock = step.up();
        if (isDiggable(world, headBlock)) return headBlock;

        // Continue along the chosen cardinal axis until that coordinate is
        // reached; never sample a diagonal line through corner blocks.
        int dx = Integer.compare(targetPos.getX(), feet.getX());
        int dz = Integer.compare(targetPos.getZ(), feet.getZ());
        boolean useX = Math.abs(targetPos.getX() - feet.getX())
            >= Math.abs(targetPos.getZ() - feet.getZ());
        int sx = useX ? dx : 0;
        int sz = useX ? 0 : dz;
        int remaining = useX ? Math.abs(targetPos.getX() - feet.getX())
            : Math.abs(targetPos.getZ() - feet.getZ());
        BlockPos cursor = feet;
        for (int i = 1; i <= Math.min(remaining, 24); i++) {
            cursor = cursor.add(sx, 0, sz);
            BlockPos atFeet = cursor;
            if (isDiggable(world, atFeet)) return atFeet;
            BlockPos atHead = cursor.up();
            if (isDiggable(world, atHead)) return atHead;
        }
        // Once the dominant axis is aligned, take the remaining axis.
        int other = useX ? Math.abs(targetPos.getZ() - cursor.getZ())
            : Math.abs(targetPos.getX() - cursor.getX());
        int ox = useX ? 0 : dx;
        int oz = useX ? dz : 0;
        for (int i = 1; i <= Math.min(other, 24); i++) {
            cursor = cursor.add(ox, 0, oz);
            if (isDiggable(world, cursor)) return cursor;
            if (isDiggable(world, cursor.up())) return cursor.up();
        }
        return null;
    }

    private static void moveAlongMiningRoute(ServerPlayerEntity bot, LivingEntity target, MiningState state) {
        if (bot == null || target == null || !bot.isAlive() || !target.isAlive()) return;
        int verticalGap = target.getBlockPos().getY() - bot.getBlockPos().getY();
        Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        if (verticalGap <= -2) {
            // Mine down first; don't walk off the current ledge while opening
            // the vertical shaft toward a lower opponent.
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setSprinting(false);
            bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
            return;
        }
        if (toward.lengthSquared() < 1.0E-5) return;
        toward = toward.normalize();
        double speed = verticalGap >= 2 ? 0.18 : 0.24;
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        boolean submerged = bot.isTouchingWater();
        boolean swimming = submerged || (state != null && state.waterCrawlActive);
        bot.setSwimming(swimming);
        bot.setSprinting(submerged || (bot.isOnGround() && verticalGap < 2));
        bot.setVelocity(toward.x * (swimming ? speed * 1.35 : speed), bot.getVelocity().y,
            toward.z * (swimming ? speed * 1.35 : speed));
    }

    /** Start a controlled crawl through a one-block-high section using the bot's own water bucket. */
    private static boolean shouldSelfWaterCrawl(ServerPlayerEntity bot, LivingEntity target, MiningState state) {
        if (state.waterCrawlActive) return hasLowCeilingAhead(bot, target);
        if (!hasLowCeilingAhead(bot, target) || bot.isTouchingWater() || isCobwebbed(bot)) return false;
        World world = bot.getEntityWorld();
        BlockPos feet = bot.getBlockPos();
        if (!world.getBlockState(feet).isAir()
            || world.getBlockState(feet.down()).getCollisionShape(world, feet.down()).isEmpty()) return false;
        int bucketSlot = findItem(bot, Items.WATER_BUCKET);
        if (bucketSlot < 0) return false;
        ItemStack bucket = bot.getInventory().getStack(bucketSlot);
        if (bucket.isEmpty() || !bucket.isOf(Items.WATER_BUCKET)) return false;
        if (!world.setBlockState(feet, Blocks.WATER.getDefaultState(), 3)) return false;
        bot.getInventory().setStack(bucketSlot, new ItemStack(Items.BUCKET));
        bot.getInventory().markDirty();
        bot.playerScreenHandler.sendContentUpdates();
        state.waterCrawlSource = feet.toImmutable();
        state.waterBucketSlot = bucketSlot;
        state.waterCrawlActive = true;
        bot.setSwimming(true);
        return true;
    }

    private static boolean hasLowCeilingAhead(ServerPlayerEntity bot, LivingEntity target) {
        if (bot == null || target == null || !bot.isAlive() || !target.isAlive()) return false;
        World world = bot.getEntityWorld();
        BlockPos nextFeet = horizontalStep(bot.getBlockPos(), target);
        if (nextFeet.equals(bot.getBlockPos())) return false;
        BlockState feetState = world.getBlockState(nextFeet);
        BlockState headState = world.getBlockState(nextFeet.up());
        return feetState.isAir() && !headState.getCollisionShape(world, nextFeet.up()).isEmpty();
    }

    private static void cleanupSelfWaterCrawl(ServerPlayerEntity bot, MiningState state) {
        if (state == null || !state.waterCrawlActive) return;
        World world = bot.getEntityWorld();
        BlockPos source = state.waterCrawlSource;
        boolean stillOurSource = source != null && world.getBlockState(source).isOf(Blocks.WATER)
            && world.getBlockState(source).getFluidState().isStill();
        if (stillOurSource) {
            world.setBlockState(source, Blocks.AIR.getDefaultState(), 3);
            int slot = state.waterBucketSlot;
            if (slot >= 0 && slot < bot.getInventory().size()) {
                ItemStack current = bot.getInventory().getStack(slot);
                if (current.isEmpty() || current.isOf(Items.BUCKET))
                    bot.getInventory().setStack(slot, new ItemStack(Items.WATER_BUCKET));
            }
            bot.getInventory().markDirty();
            bot.playerScreenHandler.sendContentUpdates();
        }
        state.waterCrawlSource = null;
        state.waterBucketSlot = -1;
        state.waterCrawlActive = false;
        bot.setSwimming(bot.isTouchingWater());
    }

    private static BlockPos horizontalStep(BlockPos feet, LivingEntity target) {
        int dx = target.getBlockPos().getX() - feet.getX();
        int dz = target.getBlockPos().getZ() - feet.getZ();
        if (Math.abs(dx) >= Math.abs(dz) && dx != 0) return feet.add(Integer.signum(dx), 0, 0);
        if (dz != 0) return feet.add(0, 0, Integer.signum(dz));
        return feet;
    }

    /** Place one supported stair block at a time when the opponent is above. */
    private static boolean tryBuildUpStep(ServerPlayerEntity bot, LivingEntity target,
                                          MiningState state, long tick) {
        if (!bot.isOnGround() || tick - state.lastBridgeTick < 8) return false;
        World world = bot.getEntityWorld();
        BlockPos feet = bot.getBlockPos();
        BlockPos step = horizontalStep(feet, target);
        if (step.equals(feet)) return false;
        BlockPos place = step;
        if (!world.getBlockState(place).isReplaceable()
            || world.getBlockState(place).getCollisionShape(world, place).isEmpty() == false) return false;
        BlockPos support = place.down();
        if (world.getBlockState(support).getCollisionShape(world, support).isEmpty()) return false;

        PlayerInventory inventory = bot.getInventory();
        int slot = -1;
        for (int i = 0; i < Math.min(36, inventory.size()); i++) {
            ItemStack stack = inventory.getStack(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item)) continue;
            BlockState candidate = item.getBlock().getDefaultState();
            if (!isSafeSolidSupport(candidate, world, place)) continue;
            slot = i;
            break;
        }
        if (slot < 0) return false;
        int selected = inventory.getSelectedSlot();
        int sourceSlot = slot;
        boolean swapped = slot >= 9;
        if (swapped) {
            inventory.swapSlotWithHotbar(slot);
            slot = selected;
        }
        inventory.setSelectedSlot(slot);
        ItemStack stack = inventory.getStack(slot);
        // Re-check after swapping: inventory contents can change between selection
        // and placement. Never cast an arbitrary item to BlockItem.
        if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem blockItem)) {
            if (swapped) inventory.swapSlotWithHotbar(sourceSlot);
            inventory.setSelectedSlot(selected);
            return false;
        }
        BlockState block = blockItem.getBlock().getDefaultState();
        if (!world.setBlockState(place, block, 3)) {
            if (swapped) inventory.swapSlotWithHotbar(sourceSlot);
            inventory.setSelectedSlot(selected);
            return false;
        }
        BotPlacedBlockTracker.record(world, place);
        stack.decrement(1);
        if (swapped) inventory.swapSlotWithHotbar(sourceSlot);
        inventory.setSelectedSlot(selected);
        inventory.markDirty();
        bot.playerScreenHandler.sendContentUpdates();
        state.lastBridgePos = place.toImmutable();
        state.lastBridgeTick = tick;
        Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        if (toward.lengthSquared() > 1.0E-5) {
            toward = toward.normalize();
            bot.setVelocity(toward.x * 0.22, Math.max(bot.getVelocity().y, 0.42), toward.z * 0.22);
        }
        bot.jump();
        return true;
    }

    private static boolean selectBestTool(ServerPlayerEntity bot, BlockState block) {
        int bestSlot = -1;
        float bestSpeed = -1.0f;
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty()) continue;
            String item = Registries.ITEM.getId(stack.getItem()).getPath();
            // Never select wind charges, food, blocks, or other random inventory items.
            boolean cobweb = block.isOf(Blocks.COBWEB);
            boolean miningTool = cobweb ? (item.endsWith("_sword"))
                : (item.endsWith("_pickaxe") || item.endsWith("_axe")
                    || item.endsWith("_shovel") || item.endsWith("_hoe") || item.equals("shears"));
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

    private static BlockPos findCobwebOnBot(ServerPlayerEntity bot) {
        World world = bot.getEntityWorld();
        BlockPos feet = bot.getBlockPos();
        BlockPos eye = BlockPos.ofFloored(bot.getEyePos());
        if (world.getBlockState(eye).isOf(Blocks.COBWEB)) return eye;
        if (world.getBlockState(feet.up()).isOf(Blocks.COBWEB)) return feet.up();
        if (world.getBlockState(feet).isOf(Blocks.COBWEB)) return feet;
        return null;
    }

    /** Only use genuinely solid, full-cube, non-fluid blocks for climbing supports. */
    private static boolean isSafeSolidSupport(BlockState state, World world, BlockPos pos) {
        if (state == null || state.isAir() || state.isReplaceable()
            || !state.getFluidState().isEmpty()
            || !state.isFullCube(world, pos)
            || state.getCollisionShape(world, pos).isEmpty()) return false;
        return !state.isOf(Blocks.TNT) && !state.isOf(Blocks.MAGMA_BLOCK)
            && !state.isOf(Blocks.CACTUS) && !state.isOf(Blocks.SLIME_BLOCK)
            && !state.isOf(Blocks.HONEY_BLOCK) && !state.isOf(Blocks.FIRE)
            && !state.isOf(Blocks.SOUL_FIRE);
    }

    /** Place one support block beneath the bot after its upward jump begins falling. */
    private static void tryPlaceUnderSelf(ServerPlayerEntity bot) {
        World world = bot.getEntityWorld();
        BlockPos place = bot.getBlockPos().down();
        if (!world.getBlockState(place).isAir()) return;
        PlayerInventory inventory = bot.getInventory();
        int selected = inventory.getSelectedSlot();
        int source = -1;
        for (int i = 0; i < Math.min(36, inventory.size()); i++) {
            ItemStack stack = inventory.getStack(i);
            if (stack.getItem() instanceof BlockItem item && !stack.isEmpty()
                && isSafeSolidSupport(item.getBlock().getDefaultState(), world, place)) {
                source = i;
                break;
            }
        }
        if (source < 0) return;
        int sourceSlot = source;
        boolean swapped = source >= 9;
        if (swapped) { inventory.swapSlotWithHotbar(source); source = selected; }
        inventory.setSelectedSlot(source);
        ItemStack stack = inventory.getStack(source);
        if (!(stack.getItem() instanceof BlockItem item) || stack.isEmpty()) {
            if (swapped) inventory.swapSlotWithHotbar(sourceSlot);
            inventory.setSelectedSlot(selected);
            return;
        }
        bot.setPitch(85.0f);
        if (world.setBlockState(place, item.getBlock().getDefaultState(), 3)) {
            BotPlacedBlockTracker.record(world, place);
            stack.decrement(1);
            inventory.markDirty();
            bot.playerScreenHandler.sendContentUpdates();
        }
        if (swapped) inventory.swapSlotWithHotbar(sourceSlot);
        inventory.setSelectedSlot(selected);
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
                world.getServer().getCommandSource().withSilent());
        } catch (CommandSyntaxException ignored) {
            // Carpet is optional; ordinary AI remains available without the command.
        }
    }
}
