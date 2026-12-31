package com.jerinex.bot.bot;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.HorizontalFacingBlock;
import net.minecraft.block.WallMountedBlock;
import net.minecraft.block.enums.BlockFace;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** Complete close-range Mole PvP Head Hitter sequence. */
public final class NemoMolePvpController {
    private static final Map<UUID, State> STATES = new HashMap<>();
    private static final Random RANDOM = new Random();
    private static final long ESCAPE_TICKS = 40L;
    private NemoMolePvpController() {}

    private enum Retry { WEB, PLATE, MOLE }
    private static final class State {
        UUID target;
        long nextWeb, nextPlate, retryTick, nextDig, escapedSince = -1L;
        long nextTrapScan;
        long nextSelfLeverScan;
        BlockPos pendingOwnLeverWater;
        long ownLeverWaterTick = -1L;
        boolean ownLeverWaterPlaced;
        final Set<BlockPos> ownLevers = new HashSet<>();
        BlockPos pendingFloorWeb;
        BlockPos pendingHeadWeb;
        BlockPos retryPos;
        Retry retry;
        int digStep;
        int fallWaitY;
        int selectedSlotBeforeRetry = -1;
        boolean retryChangedSlot;
        boolean retryWaterPlaced;
        boolean offhandActive;
        ItemStack previousOffhand = ItemStack.EMPTY;
        int cobwebSourceSlot = -1;
        int selectedSlotBeforeAim = -1;
    }

    /** Runs every server tick, independent of combat target/range, for Mole self-lever upkeep. */
    public static void tickSelfLever(ServerPlayerEntity bot, long tick) {
        if (bot == null || !bot.isAlive() || !MoleModeController.isActive(bot)) return;
        // Mole bots stay crouched for the entire time Mole mode is active.
        bot.setSneaking(true);
        State s = STATES.computeIfAbsent(bot.getUuid(), ignored -> new State());
        var world = bot.getEntityWorld();
        // Move clear of lever collision shapes instead of letting the bot remain
        // pressed against or inside a lever's small hitbox.
        Vec3d leverEscape = getLeverEscapeVector(bot);
        if (leverEscape != null) {
            Vec3d velocity = bot.getVelocity();
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setSprinting(false);
            bot.setVelocity(leverEscape.x * 0.20, velocity.y, leverEscape.z * 0.20);
        }
    // Self-lever routine: inspect the bot's feet and head once per second.
    // Try legal floor, wall, and ceiling attachments; only place a supported state.
    if (s.pendingOwnLeverWater != null && tick >= s.ownLeverWaterTick) {
        BlockPos leverPos = s.pendingOwnLeverWater;
        BlockState current = world.getBlockState(leverPos);
        if (!s.ownLeverWaterPlaced && current.isOf(Blocks.LEVER)
            && s.ownLevers.contains(leverPos)) {
            world.setBlockState(leverPos, Blocks.WATER.getDefaultState(), 3);
            s.ownLeverWaterPlaced = true;
            s.ownLeverWaterTick = tick + 3L;
            return;
        }
        if (s.ownLeverWaterPlaced) {
            if (current.isOf(Blocks.WATER)) world.setBlockState(leverPos, Blocks.AIR.getDefaultState(), 3);
            s.ownLevers.remove(leverPos);
            s.pendingOwnLeverWater = null;
            s.ownLeverWaterPlaced = false;
            BlockPos safeWeb = findSafeSideWebPosition(bot);
            if (safeWeb != null) placeWeb(bot, safeWeb);
        } else {
            s.ownLevers.remove(leverPos);
            s.pendingOwnLeverWater = null;
        }
    }

    // If one of our own levers has become part of the bot's feet/head space,
    // schedule a delayed water removal instead of allowing it to obstruct AI.
    if (s.pendingOwnLeverWater == null) {
        BlockPos bodyFeet = bot.getBlockPos();
        BlockPos bodyHead = bodyFeet.up();
        BlockPos ownInterference = s.ownLevers.contains(bodyFeet)
            && world.getBlockState(bodyFeet).isOf(Blocks.LEVER) ? bodyFeet
            : s.ownLevers.contains(bodyHead) && world.getBlockState(bodyHead).isOf(Blocks.LEVER) ? bodyHead : null;
        if (ownInterference != null) {
            s.pendingOwnLeverWater = ownInterference.toImmutable();
            s.ownLeverWaterTick = tick + 4L + RANDOM.nextInt(5); // 4–8 ticks
            s.ownLeverWaterPlaced = false;
        }
    }

    if (tick >= s.nextSelfLeverScan) {
        s.nextSelfLeverScan = tick + 20L;
        BlockPos bodyFeet = bot.getBlockPos();
        BlockPos bodyHead = bodyFeet.up();
        if (world.getBlockState(bodyFeet).isAir()) placeSelfLever(bot, s, bodyFeet);
        if (world.getBlockState(bodyHead).isAir()) placeSelfLever(bot, s, bodyHead);
    }

    }

    private static Vec3d getLeverEscapeVector(ServerPlayerEntity bot) {
        var world = bot.getEntityWorld();
        Box body = bot.getBoundingBox().expand(0.30, 0.20, 0.30);
        Vec3d away = Vec3d.ZERO;
        BlockPos center = bot.getBlockPos();
        for (int x = -1; x <= 1; x++) {
            for (int y = -1; y <= 2; y++) {
                for (int z = -1; z <= 1; z++) {
                    BlockPos pos = center.add(x, y, z);
                    BlockState state = world.getBlockState(pos);
                    if (!state.isOf(Blocks.LEVER)) continue;
                    var shape = state.getCollisionShape(world, pos);
                    if (shape.isEmpty() || !shape.getBoundingBox().offset(pos).intersects(body)) continue;
                    Vec3d delta = new Vec3d(bot.getX(), bot.getY(), bot.getZ()).subtract(Vec3d.ofCenter(pos));
                    delta = new Vec3d(delta.x, 0.0, delta.z);
                    if (delta.lengthSquared() < 1.0E-5) {
                        delta = new Vec3d(-x, 0.0, -z);
                    }
                    if (delta.lengthSquared() > 1.0E-5) away = away.add(delta.normalize());
                }
            }
        }
        return away.lengthSquared() < 1.0E-5 ? null : away.normalize();
    }

    /** Runs only in detected Mole Mode and at three blocks or closer. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || target == null || !target.isAlive()
            || !MoleModeController.isActive(bot) || bot.squaredDistanceTo(target) > 9.0
            || bot.squaredDistanceTo(target) < 4.0) {
            if (bot != null) {
                State old = STATES.get(bot.getUuid());
                if (old != null) restoreOffhand(bot, old);
                if (!bot.isAlive()) STATES.remove(bot.getUuid());
            }
            return false;
        }

        State s = STATES.computeIfAbsent(bot.getUuid(), ignored -> new State());
        if (!target.getUuid().equals(s.target)) {
            restoreOffhand(bot, s);
            s.target = target.getUuid();
            s.nextWeb = s.nextPlate = s.nextDig = s.nextTrapScan = s.nextSelfLeverScan = tick;
            s.retryPos = null;
            s.retry = null;
            s.digStep = 0;
            s.escapedSince = -1L;
            s.pendingFloorWeb = null;
            s.pendingHeadWeb = null;
        }

        var world = bot.getEntityWorld();
        BlockPos feet = target.getBlockPos();
        BlockPos head = BlockPos.ofFloored(target.getEyePos());
        BlockPos platePos = feet;
        boolean headWebbed = isHeadWebbed(target);
        boolean plateAtFeet = isPressurePlate(world.getBlockState(platePos));
        boolean headHitterActive = headWebbed && plateAtFeet;

        // Offhand cobweb is held only while the full Head Hitter position exists.
        if (headHitterActive) {
            s.escapedSince = -1L;
            equipOffhandCobweb(bot, s);
            aimAtFeet(bot, target);
        } else {
            if (s.escapedSince < 0L) s.escapedSince = tick;
            if (tick - s.escapedSince >= ESCAPE_TICKS) restoreOffhand(bot, s);
        }

        // Delayed water-clear retry. Water is placed with setblock, while the
        // water bucket is selected in the hotbar for the requested visual behavior.
        if (s.retryPos != null && tick >= s.retryTick) {
            BlockState atRetry = world.getBlockState(s.retryPos);
            if (near(bot, s.retryPos) && visible(bot, s.retryPos)) {
                if (s.retry == Retry.WEB && isLeverOrButton(atRetry)) {
                    // Head-web healing: wait ten ticks, water the interfering lever/button,
                    // then clear the water on the following tick and web the opened cell.
                    world.setBlockState(s.retryPos, Blocks.WATER.getDefaultState(), 3);
                    s.retryWaterPlaced = true;
                    s.retryTick = tick + 3L;
                    return true;
                }
                if (s.retry == Retry.WEB && atRetry.isOf(Blocks.WATER)) {
                    world.setBlockState(s.retryPos, Blocks.AIR.getDefaultState(), 3);
                    if (world.getBlockState(s.retryPos).isAir()) placeWeb(bot, s.retryPos);
                } else if (s.retry == Retry.WEB && atRetry.isAir()) {
                    placeWeb(bot, s.retryPos);
                } else if (s.retry == Retry.PLATE && (atRetry.isOf(Blocks.WATER) || isLeverOrButton(atRetry))) {
                    world.setBlockState(s.retryPos, Blocks.AIR.getDefaultState(), 3);
                    placePlate(bot, s.retryPos);
                } else if (s.retry == Retry.MOLE && (atRetry.isOf(Blocks.WATER) || isLeverOrButton(atRetry))) {
                    world.setBlockState(s.retryPos, Blocks.AIR.getDefaultState(), 3);
                    placeMole(bot, s.retryPos);
                }
            }
            if (s.retryChangedSlot && s.selectedSlotBeforeRetry >= 0) {
                bot.getInventory().setSelectedSlot(s.selectedSlotBeforeRetry);
            }
            s.retryPos = null;
            s.retry = null;
            s.retryChangedSlot = false;
            s.retryWaterPlaced = false;
            s.selectedSlotBeforeRetry = -1;
        }

        headWebbed = isHeadWebbed(target);
        plateAtFeet = isPressurePlate(world.getBlockState(platePos));

        // First head-web placement. Thereafter, only refresh an AIR head cell
        // while the pressure plate is still present; every successful refresh
        // consumes one cobweb and emits the placement sound.
        if (tick >= s.nextWeb && near(bot, head) && visible(bot, head)) {
            BlockState atHead = world.getBlockState(head);
            boolean mayPlaceInitial = !headWebbed && atHead.isAir();
            boolean mayRefresh = headWebbed && plateAtFeet && atHead.isAir();
            if (isLeverOrButton(atHead)) {
                scheduleWaterRetry(bot, s, head, Retry.WEB, tick);
            } else if ((mayPlaceInitial || mayRefresh) && !crosshairInterrupted(bot, head)) {
                placeWeb(bot, head);
            }
            s.nextWeb = tick + 2 + RANDOM.nextInt(3); // 2–4 ticks
        }

        headWebbed = isHeadWebbed(target);
        plateAtFeet = isPressurePlate(world.getBlockState(platePos));
        if (headWebbed && !plateAtFeet && tick >= s.nextPlate
            && near(bot, platePos) && visible(bot, platePos)) {
            BlockState atPlate = world.getBlockState(platePos);
            if (isLeverOrButton(atPlate)) {
                scheduleWaterRetry(bot, s, platePos, Retry.PLATE, tick);
            } else if (atPlate.isAir() && !crosshairInterrupted(bot, platePos)) {
                placePlate(bot, platePos);
            }
            s.nextPlate = tick + 3;
        }

        // Mole trap scan: every five seconds, inspect the opponent's floor and head space.
        // Once mined, fill the opening immediately; if it is replaced, retry without waiting for the next scan.
        if (s.pendingFloorWeb != null) {
            if (world.getBlockState(s.pendingFloorWeb).isAir()) {
                placeWeb(bot, s.pendingFloorWeb);
                s.pendingFloorWeb = null;
            } else if (isProtectedMoleBlock(world.getBlockState(s.pendingFloorWeb))) s.pendingFloorWeb = null;
            else if (tick % 2L == 0L) world.breakBlock(s.pendingFloorWeb, true, bot);
        }
        if (s.pendingHeadWeb != null) {
            if (world.getBlockState(s.pendingHeadWeb).isAir()) {
                placeWeb(bot, s.pendingHeadWeb);
                s.pendingHeadWeb = null;
            } else if (isProtectedMoleBlock(world.getBlockState(s.pendingHeadWeb))) s.pendingHeadWeb = null;
            else if (tick % 2L == 0L) world.breakBlock(s.pendingHeadWeb, true, bot);
        }
        if (tick >= s.nextTrapScan) {
            s.nextTrapScan = tick + 100L;
            BlockPos floor = feet.down(), overhead = feet.up();
            BlockState floorState = world.getBlockState(floor);
            if (!floorState.isAir() && !floorState.isOf(Blocks.COBWEB)
                && !isProtectedMoleBlock(floorState) && near(bot, floor) && visible(bot, floor)) {
                s.pendingFloorWeb = floor.toImmutable();
                world.breakBlock(floor, true, bot);
                if (world.getBlockState(floor).isAir() && placeWeb(bot, floor)) s.pendingFloorWeb = null;
            }
            BlockState overheadState = world.getBlockState(overhead);
            if (!overheadState.isOf(Blocks.COBWEB) && !isProtectedMoleBlock(overheadState)
                && near(bot, overhead) && visible(bot, overhead)) {
                if (overheadState.isAir()) placeWeb(bot, overhead);
                else {
                    s.pendingHeadWeb = overhead.toImmutable();
                    world.breakBlock(overhead, true, bot);
                    if (world.getBlockState(overhead).isAir()) {
                        bot.attack(target);
                        if (placeWeb(bot, overhead)) s.pendingHeadWeb = null;
                    }
                }
            }
        }

        // One finite pillar sequence: optional initial underfoot break when
        // level with the opponent, then two overhead-block/underfoot-break pairs.
        runPillarSequence(bot, target, s, tick);

        return true;
    }

    private static void runPillarSequence(ServerPlayerEntity bot, LivingEntity target, State s, long tick) {
        if (!isHeadWebbed(target) || tick < s.nextDig) return;
        var world = bot.getEntityWorld();
        BlockPos under = bot.getBlockPos().down();

        if (s.digStep == 0) {
            if (bot.getBlockPos().getY() != target.getBlockPos().getY()) {
                s.digStep = 1; // opponent is lower: skip the initial same-level mine
            } else if (world.getBlockState(under).isAir()) {
                s.digStep = 1;
            } else if (near(bot, under) && visible(bot, under) && !crosshairInterrupted(bot, under)) {
                s.fallWaitY = bot.getBlockPos().getY();
                world.breakBlock(under, true, bot);
                s.digStep = 10;
                s.nextDig = tick + 2;
            }
            return;
        }
        if (s.digStep == 10 || s.digStep == 20 || s.digStep == 30) {
            if (bot.getBlockPos().getY() < s.fallWaitY) {
                s.digStep = s.digStep == 10 ? 1 : s.digStep == 20 ? 3 : 5;
                s.nextDig = tick + 1;
            }
            return;
        }
        if (s.digStep == 5) return;

        if (s.digStep == 1 || s.digStep == 3) {
            BlockPos overhead = bot.getBlockPos().up(2);
            if (!near(bot, overhead) || !visible(bot, overhead)) return;
            BlockState at = world.getBlockState(overhead);
            if (isLeverOrButton(at)) {
                scheduleWaterRetry(bot, s, overhead, Retry.MOLE, tick);
                return;
            }
            if (at.isAir() && !crosshairInterrupted(bot, overhead) && placeMole(bot, overhead)) {
                // Looking straight up and selecting the actual Mole block is part
                // of the placement routine, not a repeated mining loop.
                s.digStep = s.digStep == 1 ? 2 : 4;
                s.nextDig = tick + 2;
            }
            return;
        }

        if (s.digStep == 2 || s.digStep == 4) {
            under = bot.getBlockPos().down();
            if (!world.getBlockState(under).isAir() && near(bot, under)
                && visible(bot, under) && !crosshairInterrupted(bot, under)) {
                s.fallWaitY = bot.getBlockPos().getY();
                world.breakBlock(under, true, bot);
                s.digStep = s.digStep == 2 ? 20 : 30;
                s.nextDig = tick + 2;
            }
        }
    }

    private static boolean isHeadWebbed(LivingEntity target) {
        var world = target.getEntityWorld();
        BlockPos feet = target.getBlockPos();
        return world.getBlockState(feet.up()).isOf(Blocks.COBWEB)
            || world.getBlockState(BlockPos.ofFloored(target.getEyePos())).isOf(Blocks.COBWEB);
    }

    private static boolean near(ServerPlayerEntity bot, BlockPos pos) {
        return bot.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos)) <= 9.0;
    }

    private static boolean visible(ServerPlayerEntity bot, BlockPos pos) {
        var hit = bot.getEntityWorld().raycast(new RaycastContext(bot.getEyePos(), Vec3d.ofCenter(pos),
            RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, bot));
        return hit.getType() == HitResult.Type.MISS
            || (hit instanceof BlockHitResult blockHit && blockHit.getBlockPos().equals(pos));
    }

    private static boolean crosshairInterrupted(ServerPlayerEntity bot, BlockPos intended) {
        HitResult hit = bot.raycast(3.0, 1.0f, false);
        if (!(hit instanceof BlockHitResult blockHit) || hit.getType() != HitResult.Type.BLOCK
            || blockHit.getBlockPos().equals(intended)) return false;
        BlockState state = bot.getEntityWorld().getBlockState(blockHit.getBlockPos());
        return isLeverOrButton(state) || state.isOf(Blocks.COBWEB);
    }

    private static void scheduleWaterRetry(ServerPlayerEntity bot, State s, BlockPos pos, Retry retry, long tick) {
        if (!isLeverOrButton(bot.getEntityWorld().getBlockState(pos)) || !near(bot, pos)
            || !visible(bot, pos)) return;
        if (pos.equals(s.retryPos) && retry == s.retry) return;
        s.retryPos = pos;
        s.retry = retry;
        s.retryTick = retry == Retry.WEB ? tick + 10L : tick + 3 + RANDOM.nextInt(3); // head-web healing waits ten ticks; other actions 3–5 ticks
        s.retryWaterPlaced = false;
        int waterSlot = findHotbarItem(bot, Items.WATER_BUCKET);
        if (waterSlot >= 0) {
            s.selectedSlotBeforeRetry = bot.getInventory().getSelectedSlot();
            bot.getInventory().setSelectedSlot(waterSlot);
            s.retryChangedSlot = true;
        }
        if (retry != Retry.WEB) bot.getEntityWorld().setBlockState(pos, Blocks.WATER.getDefaultState(), 3);
    }

    private static boolean placeSelfLever(ServerPlayerEntity bot, State s, BlockPos pos) {
        var world = bot.getEntityWorld();
        if (!world.getBlockState(pos).isAir()) return false;
        int slot = findItem(bot, Items.LEVER);
        if (slot < 0) return false;
        BlockState lever = null;
        // Try every legal attachment: floor, each wall, and ceiling. Only a
        // state whose support check succeeds may be placed, so no floating levers.
        for (BlockFace face : BlockFace.values()) {
            for (Direction direction : new Direction[]{Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST}) {
                BlockState candidate = Blocks.LEVER.getDefaultState()
                    .with(WallMountedBlock.FACE, face)
                    .with(HorizontalFacingBlock.FACING, direction);
                if (candidate.canPlaceAt(world, pos)) {
                    lever = candidate;
                    break;
                }
            }
            if (lever != null) break;
        }
        if (lever == null || !world.setBlockState(pos, lever, 3)) return false;
        bot.getInventory().getStack(slot).decrement(1);
        bot.getInventory().markDirty();
        s.ownLevers.add(pos.toImmutable());
        BotPlacedBlockTracker.record(world, pos);
        world.playSound(null, pos, SoundEvents.BLOCK_LEVER_CLICK, SoundCategory.BLOCKS, 0.7f, 0.8f);
        return true;
    }

    private static BlockPos findSafeSideWebPosition(ServerPlayerEntity bot) {
        var world = bot.getEntityWorld();
        BlockPos feet = bot.getBlockPos();
        net.minecraft.util.math.Box body = bot.getBoundingBox();
        Direction[] directions = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        for (Direction direction : directions) {
            BlockPos candidate = feet.offset(direction);
            if (!world.getBlockState(candidate).isAir()) continue;
            net.minecraft.util.math.Box cell = new net.minecraft.util.math.Box(candidate);
            if (cell.intersects(body)) continue;
            BlockState web = Blocks.COBWEB.getDefaultState();
            if (web.canPlaceAt(world, candidate) && hasWebSupport(world, candidate)) return candidate;
        }
        return null;
    }

    private static boolean hasWebSupport(net.minecraft.world.World world, BlockPos pos) {
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = pos.offset(direction);
            BlockState state = world.getBlockState(neighbor);
            if (state.isSolidBlock(world, neighbor) && !state.isOf(Blocks.COBWEB)
                && !state.isOf(Blocks.WATER)) return true;
        }
        return false;
    }

    private static boolean placeWeb(ServerPlayerEntity bot, BlockPos pos) {
        if (!bot.getEntityWorld().getBlockState(pos).isAir()) return false;
        int slot = find(bot, Blocks.COBWEB);
        if (slot < 0) return false;
        if (!bot.getEntityWorld().setBlockState(pos, Blocks.COBWEB.getDefaultState(), 3)) return false;
        bot.getInventory().getStack(slot).decrement(1);
        bot.getInventory().markDirty();
        bot.getEntityWorld().playSound(null, pos, SoundEvents.BLOCK_COBWEB_PLACE,
            SoundCategory.BLOCKS, 1.0f, 0.9f + RANDOM.nextFloat() * 0.2f);
        return true;
    }

    private static boolean placePlate(ServerPlayerEntity bot, BlockPos pos) {
        if (!bot.getEntityWorld().getBlockState(pos).isAir()) return false;
        for (int i = 0; i < bot.getInventory().size(); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item)
                || !Registries.BLOCK.getId(item.getBlock()).getPath().endsWith("_pressure_plate")) continue;
            if (bot.getEntityWorld().setBlockState(pos, item.getBlock().getDefaultState(), 3)) {
                stack.decrement(1);
                bot.getInventory().markDirty();
                return true;
            }
        }
        return false;
    }

    private static boolean placeMole(ServerPlayerEntity bot, BlockPos pos) {
        if (!bot.getEntityWorld().getBlockState(pos).isAir()) return false;
        int slot = findMoleBlock(bot);
        if (slot < 0) return false;
        ItemStack stack = bot.getInventory().getStack(slot);
        Block block = ((BlockItem) stack.getItem()).getBlock();
        if (slot >= 9 && slot < 36) bot.getInventory().swapSlotWithHotbar(slot);
        else if (slot < 9) bot.getInventory().setSelectedSlot(slot);
        bot.setPitch(-90.0f);
        if (!bot.getEntityWorld().setBlockState(pos, block.getDefaultState(), 3)) return false;
        stack.decrement(1);
        bot.getInventory().markDirty();
        return true;
    }

    private static int find(ServerPlayerEntity bot, Block block) {
        for (int i = 0; i < bot.getInventory().size(); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (stack.getItem() instanceof BlockItem item && item.getBlock() == block) return i;
        }
        return -1;
    }

    private static boolean isProtectedMoleBlock(BlockState state) {
        String id = Registries.BLOCK.getId(state.getBlock()).getPath();
        return state.isOf(Blocks.BEDROCK) || state.isOf(Blocks.OBSIDIAN)
            || state.isOf(Blocks.CRYING_OBSIDIAN) || id.endsWith("_wool")
            || id.equals("nether_wart_block");
    }

    /** Called after the main combat loop confirms a successful hit. */
    public static void onSuccessfulHit(ServerPlayerEntity bot, LivingEntity target) {
        if (bot == null || target == null || !MoleModeController.isActive(bot)) return;
        var world = bot.getEntityWorld();
        BlockPos feet = bot.getBlockPos();
        if (world.getBlockState(feet.up()).isOf(Blocks.COBWEB)
            || world.getBlockState(BlockPos.ofFloored(bot.getEyePos())).isOf(Blocks.COBWEB)) {
            float yaw = net.minecraft.util.math.MathHelper.wrapDegrees(bot.getYaw() + 180.0f);
            bot.setYaw(yaw); bot.setHeadYaw(yaw); return;
        }
        var box = target.getBoundingBox();
        BlockPos best = null; double bestDistance = Double.MAX_VALUE;
        for (int x = net.minecraft.util.math.MathHelper.floor(box.minX) - 1; x <= net.minecraft.util.math.MathHelper.floor(box.maxX) + 1; x++)
            for (int y = net.minecraft.util.math.MathHelper.floor(box.minY); y <= net.minecraft.util.math.MathHelper.floor(box.maxY); y++)
                for (int z = net.minecraft.util.math.MathHelper.floor(box.minZ) - 1; z <= net.minecraft.util.math.MathHelper.floor(box.maxZ) + 1; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!isLeverOrButton(world.getBlockState(pos))) continue;
                    double d = target.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos));
                    if (d < bestDistance) { bestDistance = d; best = pos; }
                }
        if (best != null) {
            Vec3d from = bot.getEyePos(), to = Vec3d.ofCenter(best);
            float yaw = (float)(Math.atan2(to.z - from.z, to.x - from.x) * 180.0 / Math.PI) - 90.0f;
            bot.setYaw(yaw); bot.setHeadYaw(yaw);
        }
    }

    private static int findMoleBlock(ServerPlayerEntity bot) {
        for (int i = 0; i < bot.getInventory().size(); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item)) continue;
            String id = Registries.BLOCK.getId(item.getBlock()).getPath();
            if (id.endsWith("_wool") || id.equals("obsidian") || id.equals("crying_obsidian")
                || id.equals("nether_wart_block")) return i;
        }
        return -1;
    }

    private static int findItem(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int i = 0; i < bot.getInventory().size(); i++) {
            if (bot.getInventory().getStack(i).isOf(item)) return i;
        }
        return -1;
    }

    private static int findHotbarItem(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int i = 0; i < 9; i++) if (bot.getInventory().getStack(i).isOf(item)) return i;
        return -1;
    }

    private static void equipOffhandCobweb(ServerPlayerEntity bot, State s) {
        ItemStack offhand = bot.getOffHandStack();
        if (offhand.isOf(Items.COBWEB)) return;
        int source = find(bot, Blocks.COBWEB);
        if (source < 0) return;
        ItemStack sourceStack = bot.getInventory().getStack(source);
        s.previousOffhand = offhand.copy();
        s.cobwebSourceSlot = source;
        int emptyForOldOffhand = offhand.isEmpty() ? -1 : findEmptyMainSlot(bot);
        if (!offhand.isEmpty() && emptyForOldOffhand < 0) return;
        if (!offhand.isEmpty()) bot.getInventory().setStack(emptyForOldOffhand, offhand.copy());
        ItemStack oneWeb = sourceStack.copy();
        oneWeb.setCount(1);
        sourceStack.decrement(1);
        bot.getInventory().setStack(40, oneWeb);
        bot.getInventory().markDirty();
        s.offhandActive = true;
    }

    private static void restoreOffhand(ServerPlayerEntity bot, State s) {
        if (!s.offhandActive) return;
        ItemStack web = bot.getOffHandStack().copy();
        if (!web.isEmpty()) {
            int destination = s.cobwebSourceSlot >= 0
                && s.cobwebSourceSlot < 36 && bot.getInventory().getStack(s.cobwebSourceSlot).isEmpty()
                ? s.cobwebSourceSlot : findEmptyMainSlot(bot);
            if (destination >= 0) {
                ItemStack existing = bot.getInventory().getStack(destination);
                if (existing.isEmpty()) bot.getInventory().setStack(destination, web);
                else if (ItemStack.areItemsAndComponentsEqual(existing, web)
                    && existing.getCount() + web.getCount() <= existing.getMaxCount()) {
                    existing.increment(web.getCount());
                } else {
                    int empty = findEmptyMainSlot(bot);
                    if (empty >= 0) bot.getInventory().setStack(empty, web);
                }
            }
        }
        bot.getInventory().setStack(40, s.previousOffhand.copy());
        bot.getInventory().markDirty();
        s.offhandActive = false;
        s.previousOffhand = ItemStack.EMPTY;
        s.cobwebSourceSlot = -1;
    }

    private static int findEmptyMainSlot(ServerPlayerEntity bot) {
        for (int i = 0; i < 36; i++) if (bot.getInventory().getStack(i).isEmpty()) return i;
        return -1;
    }

    private static void aimAtFeet(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d from = bot.getEyePos();
        Vec3d to = new Vec3d(target.getX(), target.getY() + 0.1, target.getZ());
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) (-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        bot.setYaw(yaw);
        bot.setHeadYaw(yaw);
        bot.setPitch(pitch);
    }

    private static boolean isPressurePlate(BlockState state) {
        return Registries.BLOCK.getId(state.getBlock()).getPath().endsWith("_pressure_plate");
    }

    private static boolean isLeverOrButton(BlockState state) {
        String id = Registries.BLOCK.getId(state.getBlock()).getPath();
        return id.equals("lever") || id.endsWith("_lever") || id.endsWith("_button");
    }
}
