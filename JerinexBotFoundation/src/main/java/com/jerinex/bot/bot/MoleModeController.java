package com.jerinex.bot.bot;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.Items;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Underground PvP behavior. All opponent-directed block interactions are gated by
 * close range and real entity line-of-sight; the controller never places through terrain.
 */
public final class MoleModeController {
    private static final Map<UUID, State> STATES = new HashMap<>();

    private static final class State {
        long nextAirCheck;
        long nextTrapCheck;
        long nextDownCheck;
        long nextPressureCheck;
        long pendingLookTick = -1;
        String pendingLook;
        BlockPos miningPos;
        BlockPos delayedMinePos;
        long delayedMineTick = -1;
        BlockPos pendingRescueLeverPos;
        BlockPos pendingMoleWebPos;
        long postTrapPlaceTick = -1;
        long nextHealTick;
        BlockPos pendingWaterPos;
        BlockPos pendingWaterMinePos;
        BlockPos pendingPressurePlateMinePos;
        long pendingWaterTick = -1;
        boolean pendingWaterPlacesWeb;
        boolean pendingWaterPostTrap;
        boolean mineOneBlock;
        BlockPos lastDownMineTargetPos;
        boolean active;
    }

    private MoleModeController() {}

    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || !bot.isAlive() || target == null || !target.isAlive()) {
            reset(bot);
            return false;
        }
        State state = STATES.computeIfAbsent(bot.getUuid(), ignored -> new State());
        if (state.nextTrapCheck == 0) state.nextTrapCheck = tick + 100 + Math.floorMod(tick + bot.getUuid().hashCode(), 101);
        if (state.nextPressureCheck == 0) state.nextPressureCheck = tick + 300;
        state.active = isMoleEnvironment(bot);
        // Mole Mode keeps the fake player crouched throughout its combat and trap behavior.
        if (state.active) {
            bot.setSneaking(true);
            placeBlockAboveIfAir(bot);
            // Clear the crawl-height space with a wool/mole block before resuming combat.
            // This helper deliberately does not return from tick: normal PvP aiming and
            // attacking continue in the same AI tick after the placement.
            placeMoleBlockAtTwoAbove(bot);
        }
        // A water pulse only completes its queued action if the water is still there.
        // If another block (for example a lever/button) replaced it, cancel the follow-up.
        if (state.pendingWaterPos != null && tick >= state.pendingWaterTick) {
            BlockPos waterPos = state.pendingWaterPos;
            boolean waterStillThere = world(bot).getBlockState(waterPos).isOf(Blocks.WATER);
            if (waterStillThere) {
                world(bot).setBlockState(waterPos, Blocks.AIR.getDefaultState(), 3);
                world(bot).playSound(null, waterPos, SoundEvents.ITEM_BUCKET_FILL,
                    SoundCategory.BLOCKS, 1.0f, 1.0f);
                if (state.pendingWaterPlacesWeb && world(bot).getBlockState(waterPos).isAir()) {
                    world(bot).setBlockState(waterPos, Blocks.COBWEB.getDefaultState(), 3);
                    world(bot).playSound(null, waterPos, SoundEvents.BLOCK_COBWEB_PLACE,
                        SoundCategory.BLOCKS, 1.0f, 1.0f);
                    if (state.pendingWaterMinePos != null) {
                        state.delayedMinePos = state.pendingWaterMinePos;
                        state.delayedMineTick = tick + 3;
                    }
                    if (state.pendingWaterPostTrap) state.postTrapPlaceTick = tick + 4;
                }
            }
            state.pendingWaterPos = null;
            state.pendingWaterMinePos = null;
            state.pendingWaterTick = -1;
            state.pendingWaterPlacesWeb = false;
            state.pendingWaterPostTrap = false;
        }

        // Directional knockback applies to confirmed hits even outside Mole Mode.
        if (state.pendingLook != null && tick >= state.pendingLookTick) {
            runPlayerCommand(bot, "look " + state.pendingLook);
            state.pendingLook = null;
            state.pendingLookTick = -1;
            // Do not let the normal aimbot overwrite this one-tick displacement look.
            return true;
        }
        if (!state.active) {
            stopMining(bot, state);
            return false;
        }

        // When the opponent is webbed, prioritize real ordinary-food use over
        // trap/mining actions. Keep the item-use action alive until eating ends.
        if (isEntityWebbed(target) && bot.getHealth() <= 14.0f
            && bot.getHungerManager().getFoodLevel() < 20) {
            if (bot.isUsingItem() && bot.getActiveItem() != null
                && bot.getActiveItem().get(DataComponentTypes.FOOD) != null) return true;
            if (tick >= state.nextHealTick) {
                state.nextHealTick = tick + 10;
                if (startEating(bot)) return true;
            }
        }

        if (state.pendingPressurePlateMinePos != null
            && !isPressurePlate(world(bot).getBlockState(state.pendingPressurePlateMinePos))) {
            if (state.miningPos != null && state.miningPos.equals(state.pendingPressurePlateMinePos)) {
                runPlayerCommand(bot, "stop");
                state.miningPos = null;
            }
            state.pendingPressurePlateMinePos = null;
        }

        if (state.pendingRescueLeverPos != null && state.miningPos != null
            && !world(bot).getBlockState(state.miningPos).isOf(Blocks.COBWEB)) {
            runPlayerCommand(bot, "stop");
            state.miningPos = null;
            BlockPos leverPos = state.pendingRescueLeverPos;
            state.pendingRescueLeverPos = null;
            if (leverPos != null && placeSupportedRedstoneBlock(bot, leverPos, true)) {
                world(bot).playSound(null, leverPos, SoundEvents.BLOCK_LEVER_CLICK,
                    SoundCategory.BLOCKS, 0.8f, 1.0f);
            }
        }

        // Protected mole blocks are broken only for the requested web-and-drop sequence.
        if (state.pendingMoleWebPos != null && world(bot).getBlockState(state.pendingMoleWebPos).isAir()) {
            BlockPos opened = state.pendingMoleWebPos;
            state.pendingMoleWebPos = null;
            runPlayerCommand(bot, "stop");
            state.miningPos = null;
            world(bot).setBlockState(opened, Blocks.COBWEB.getDefaultState(), 3);
            world(bot).playSound(null, opened, SoundEvents.BLOCK_COBWEB_PLACE, SoundCategory.BLOCKS, 1.0f, 1.0f);
            if (target.getBlockPos().getY() == bot.getBlockPos().getY() && isDiggable(world(bot), opened.down())) {
                state.miningPos = opened.down().toImmutable();
                state.mineOneBlock = true;
                selectBestMiningTool(bot, world(bot).getBlockState(state.miningPos));
                aimAt(bot, state.miningPos);
                runPlayerCommand(bot, "attack continuous");
                return true;
            }
        }
        if (state.delayedMinePos != null && tick >= state.delayedMineTick) {
            BlockPos mine = state.delayedMinePos;
            state.delayedMinePos = null;
            state.delayedMineTick = -1;
            if (isProtectedMoleBlock(world(bot).getBlockState(mine))) {
                state.pendingMoleWebPos = mine.toImmutable();
                state.miningPos = mine.toImmutable();
                selectBestMiningTool(bot, world(bot).getBlockState(mine));
                aimAt(bot, mine);
                runPlayerCommand(bot, "attack continuous");
                return true;
            }
            if (isDiggable(world(bot), mine)) {
                state.miningPos = mine;
                state.mineOneBlock = true;
                selectBestMiningTool(bot, world(bot).getBlockState(mine));
                aimAt(bot, mine);
                runPlayerCommand(bot, "attack continuous");
                return true;
            }
        }

        if (tick >= state.nextDownCheck) {
            state.nextDownCheck = tick + 40;
            boolean close = bot.squaredDistanceTo(target) <= 9.0;
            boolean targetBelow = target.getBlockPos().getY() < bot.getBlockPos().getY();
            if (close && targetBelow && !target.getBlockPos().equals(state.lastDownMineTargetPos)) {
                BlockPos down = bot.getBlockPos().down();
                if (isDiggable(world(bot), down)) {
                    state.lastDownMineTargetPos = target.getBlockPos().toImmutable();
                    state.miningPos = down;
                    state.mineOneBlock = true;
                    selectBestMiningTool(bot, world(bot).getBlockState(down));
                    aimAt(bot, down);
                    runPlayerCommand(bot, "attack continuous");
                    return true;
                }
            } else {
                stopMining(bot, state);
            }
        }
        // Stop a one-block trap/down-mining action as soon as its exact block is gone.
        // Without this, Carpet's continuous attack keeps mining the next block and
        // can dig an escape tunnel directly beneath the opponent.
        if (state.mineOneBlock && state.miningPos != null
            && world(bot).getBlockState(state.miningPos).isAir()) {
            runPlayerCommand(bot, "stop");
            state.miningPos = null;
            state.mineOneBlock = false;
        }
        // Keep ownership of the view only while the current block is still present.
        if (state.miningPos != null) return true;

        BlockPos pressurePlatePos = isPressurePlate(world(bot).getBlockState(bot.getBlockPos()))
            ? bot.getBlockPos()
            : (isPressurePlate(world(bot).getBlockState(bot.getBlockPos().down()))
                ? bot.getBlockPos().down() : null);
        if (pressurePlatePos != null && state.pendingPressurePlateMinePos == null) {
            // Start mining a plate as soon as it is detected; never water it.
            selectBestMiningTool(bot, world(bot).getBlockState(pressurePlatePos));
            aimAt(bot, pressurePlatePos);
            runPlayerCommand(bot, "attack continuous");
            state.miningPos = pressurePlatePos.toImmutable();
            state.pendingPressurePlateMinePos = pressurePlatePos.toImmutable();
            return true;
        }

        boolean canInteractWithTarget = bot.squaredDistanceTo(target) <= 9.0 && bot.canSee(target);
        if (canInteractWithTarget && tick >= state.nextAirCheck) {
            state.nextAirCheck = tick + 20;
            World world = bot.getEntityWorld();
            BlockPos feet = target.getBlockPos();
            BlockPos head = BlockPos.ofFloored(target.getEyePos());
            if (world.getBlockState(head).isAir() && placeSupportedRedstoneBlock(bot, head, true)) {
                world.playSound(null, head, SoundEvents.BLOCK_LEVER_CLICK,
                    SoundCategory.BLOCKS, 0.8f, 1.0f);
            }
            if (world.getBlockState(feet).isAir() && placeSupportedRedstoneBlock(bot, feet, false)) {
                world.playSound(null, feet, SoundEvents.BLOCK_STONE_BUTTON_CLICK_ON,
                    SoundCategory.BLOCKS, 0.8f, 1.0f);
            }
        }

        if (canInteractWithTarget && tick >= state.nextTrapCheck) {
            state.nextTrapCheck = tick + 100 + Math.floorMod(target.getUuid().hashCode() + (int)tick, 101);
            BlockPos head = BlockPos.ofFloored(target.getEyePos());
            // Do not run the water/head-web sequence while the opponent is already
            // caught in a lever/button hitbox. Let the hit displacement handle that.
            if (isLeverOrButton(world(bot).getBlockState(head))
                && !isTargetCaughtByLeverHitbox(target) && canUseWaterSetblock(bot)) {
                selectHotbarItem(bot, Items.WATER_BUCKET);
                world(bot).setBlockState(head, Blocks.WATER.getDefaultState(), 3);
                world(bot).playSound(null, head, SoundEvents.ITEM_BUCKET_EMPTY,
                    SoundCategory.BLOCKS, 1.0f, 1.0f);
                state.pendingWaterPos = head.toImmutable();
                state.pendingWaterMinePos = target.getBlockPos().down().toImmutable();
                state.pendingWaterTick = tick + (Math.floorMod(tick + bot.getUuid().hashCode(), 2) == 0 ? 4 : 7);
                state.pendingWaterPlacesWeb = true;
                state.pendingWaterPostTrap = true;
            }
        }

        if (state.postTrapPlaceTick >= 0 && tick >= state.postTrapPlaceTick) {
            state.postTrapPlaceTick = -1;
            placePostTrapStructure(bot);
        }

        if (tick >= state.nextPressureCheck) {
            state.nextPressureCheck = tick + 300;
            BlockPos head = BlockPos.ofFloored(bot.getEyePos());
            BlockPos feet = bot.getBlockPos();
            BlockPos platePos = isPressurePlate(world(bot).getBlockState(feet)) ? feet
                : (isPressurePlate(world(bot).getBlockState(feet.down())) ? feet.down() : null);
            if (platePos != null) {
                // Pressure plates are mined, never water-bucketed or overwritten.
                selectBestMiningTool(bot, world(bot).getBlockState(platePos));
                aimAt(bot, platePos);
                runPlayerCommand(bot, "attack continuous");
                state.miningPos = platePos.toImmutable();
                state.pendingPressurePlateMinePos = platePos.toImmutable();
                return true;
            }
            if (world(bot).getBlockState(head).isOf(Blocks.COBWEB)
                || world(bot).getBlockState(feet.up()).isOf(Blocks.COBWEB)) {
                selectBestMiningTool(bot, world(bot).getBlockState(head).isOf(Blocks.COBWEB)
                    ? world(bot).getBlockState(head) : world(bot).getBlockState(feet.up()));
                aimAt(bot, head);
                runPlayerCommand(bot, "attack continuous");
                state.miningPos = head.toImmutable();
                // The lever is placed immediately after the head cobweb is actually mined.
                state.pendingRescueLeverPos = findAdjacentAirBesideSolid(bot, head);
                return true;
            }
        }

        // Mole mode never starts a wind-charge heal. Use ordinary food, with a
        // brief self water/air/web reset only when the opponent is not already webbed.
        if (tick >= state.nextHealTick && bot.getHealth() <= 14.0f && hasFood(bot)) {
            state.nextHealTick = tick + 10;
            if (!isEntityWebbed(target) && !isEntityWebbed(bot) && canUseWaterSetblock(bot)) {
                BlockPos ownHead = BlockPos.ofFloored(bot.getEyePos());
                BlockPos ownFeet = bot.getBlockPos();
                BlockPos webPos = world(bot).getBlockState(ownHead).isAir() ? ownHead
                    : (world(bot).getBlockState(ownFeet).isAir() ? ownFeet : null);
                if (webPos != null && state.pendingWaterPos == null) {
                    world(bot).setBlockState(webPos, Blocks.WATER.getDefaultState(), 3);
                    world(bot).playSound(null, webPos, SoundEvents.ITEM_BUCKET_EMPTY,
                        SoundCategory.BLOCKS, 1.0f, 1.0f);
                    state.pendingWaterPos = webPos.toImmutable();
                    state.pendingWaterMinePos = null;
                    state.pendingWaterTick = tick + 3;
                    state.pendingWaterPlacesWeb = true;
                    state.pendingWaterPostTrap = false;
                }
            }
            if (startEating(bot)) return true;
        }
        return false;
    }

    public static boolean isActive(ServerPlayerEntity bot) {
        State state = bot == null ? null : STATES.get(bot.getUuid());
        return state != null && state.active;
    }

    /** Called only after BotAiController confirms that the target actually lost health. */
    public static void onSuccessfulHit(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || target == null) return;
        State state = STATES.get(bot.getUuid());
        if (state == null) return;

        String direction = null;
        BlockPos center = target.getBlockPos();

        // A cobweb two to five blocks directly above the bot always triggers back-look.
        for (int up = 2; up <= 5; up++) {
            if (world(bot).getBlockState(bot.getBlockPos().up(up)).isOf(Blocks.COBWEB)) {
                direction = "back";
                break;
            }
        }

        // Knock away from the lever hitbox: lever on target-right means look-left,
        // and lever on target-left means look-right. One confirmed hit, then one look.
        if (direction == null) {
            double yaw = Math.toRadians(target.getYaw());
            Vec3d right = new Vec3d(Math.cos(yaw), 0.0, Math.sin(yaw));
            double nearestSide = 0.35;
            for (BlockPos pos : new BlockPos[] {
                center.north(), center.south(), center.east(), center.west(),
                center.up().north(), center.up().south(), center.up().east(), center.up().west()
            }) {
                if (!isLeverOrButton(world(bot).getBlockState(pos))) continue;
                Vec3d offset = Vec3d.ofCenter(pos).subtract(
                    new Vec3d(target.getX(), target.getY(), target.getZ()));
                double side = offset.dotProduct(right);
                if (Math.abs(side) > Math.abs(nearestSide)) {
                    nearestSide = side;
                    direction = side > 0.0 ? "left" : "right";
                }
            }
        }
        if (direction != null) {
            state.pendingLook = direction;
            state.pendingLookTick = tick + 1;
        }
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        State state = STATES.remove(bot.getUuid());
        if (state != null) stopMining(bot, state);
    }

    /**
     * Adds the three-block head-side pillar, then uses the bot's carried lever
     * with the same Carpet player commands requested for feet/head placements.
     */
    private static void placePostTrapStructure(ServerPlayerEntity bot) {
        World world = world(bot);
        BlockPos feet = bot.getBlockPos();

        // Face upward and select a full-block hotbar item before placing the pillar.
        int blockSlot = -1;
        BlockState pillarState = null;
        for (int slot = 0; slot < 9; slot++) {
            var stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof net.minecraft.item.BlockItem blockItem)) continue;
            BlockState candidate = blockItem.getBlock().getDefaultState();
            if (candidate.getCollisionShape(world, feet.up(2)).isEmpty()) continue;
            blockSlot = slot + 1;
            pillarState = candidate;
            break;
        }
        // Never tower into a roof: the first block directly above the bot must be air.
        if (blockSlot >= 0 && pillarState != null && world.getBlockState(feet.up()).isAir()) {
            runPlayerCommand(bot, "look up");
            runPlayerCommand(bot, "hotbar " + blockSlot);
            for (int y = 2; y <= 4; y++) {
                BlockPos above = feet.up(y);
                if (world.getBlockState(above).isAir()) world.setBlockState(above, pillarState, 3);
            }
        }

        int leverSlot = -1;
        for (int slot = 0; slot < 9; slot++) {
            if (bot.getInventory().getStack(slot).isOf(Items.LEVER)) {
                leverSlot = slot + 1;
                break;
            }
        }
        if (leverSlot < 0) return;
        BlockPos leftWall = sideFromYaw(bot, true);
        BlockPos rightWall = sideFromYaw(bot, false);
        boolean hasLeftWall = !world.getBlockState(leftWall).getCollisionShape(world, leftWall).isEmpty();
        boolean hasRightWall = !world.getBlockState(rightWall).getCollisionShape(world, rightWall).isEmpty();

        // Carpet command order: aim first, select the lever, then use.
        if (hasLeftWall || hasRightWall) {
            runPlayerCommand(bot, hasLeftWall ? "look left" : "look right");
            runPlayerCommand(bot, "hotbar " + leverSlot);
            runPlayerCommand(bot, "use");
        } else {
            runPlayerCommand(bot, "look down");
            runPlayerCommand(bot, "hotbar " + leverSlot);
            runPlayerCommand(bot, "use");
            runPlayerCommand(bot, "use");
        }
        bot.setSneaking(true);
    }

    private static BlockPos sideFromYaw(ServerPlayerEntity bot, boolean left) {
        double yaw = Math.toRadians(bot.getYaw() + (left ? -90.0 : 90.0));
        int x = (int)Math.round(-Math.sin(yaw));
        int z = (int)Math.round(Math.cos(yaw));
        return bot.getBlockPos().add(x, 0, z);
    }

    private static boolean isEntityWebbed(LivingEntity entity) {
        BlockPos feet = entity.getBlockPos();
        World world = entity.getEntityWorld();
        return world.getBlockState(feet).isOf(Blocks.COBWEB)
            || world.getBlockState(feet.up()).isOf(Blocks.COBWEB)
            || world.getBlockState(BlockPos.ofFloored(entity.getEyePos())).isOf(Blocks.COBWEB);
    }

    private static void placeBlockAboveIfAir(ServerPlayerEntity bot) {
        BlockPos above = bot.getBlockPos().up();
        if (!world(bot).getBlockState(above).isAir()) return;
        BlockState block = findSolidInventoryBlock(bot, above);
        if (block != null) world(bot).setBlockState(above, block, 3);
    }

    private static void placeMoleBlockAtTwoAbove(ServerPlayerEntity bot) {
        BlockPos placePos = bot.getBlockPos().up(2);
        World world = world(bot);
        if (!world.getBlockState(placePos).isAir()) return;

        // Prefer wool, then another protected Mole block. Only use a hotbar slot
        // because the requested sequence is to look up, select the block, place it,
        // and immediately hand control back to the normal fight AI.
        int selectedSlot = -1;
        BlockState selectedState = null;
        for (int pass = 0; pass < 2 && selectedSlot < 0; pass++) {
            for (int slot = 0; slot < 9; slot++) {
                var stack = bot.getInventory().getStack(slot);
                if (stack.isEmpty() || !(stack.getItem() instanceof net.minecraft.item.BlockItem blockItem)) continue;
                BlockState candidate = blockItem.getBlock().getDefaultState();
                String id = Registries.BLOCK.getId(blockItem.getBlock()).getPath();
                boolean wool = id.endsWith("_wool");
                boolean moleBlock = isProtectedMoleBlock(candidate);
                if ((pass == 0 && !wool) || (pass == 1 && (wool || !moleBlock))) continue;
                if (candidate.getCollisionShape(world, placePos).isEmpty()
                    || !candidate.getFluidState().isEmpty()) continue;
                selectedSlot = slot;
                selectedState = candidate;
                break;
            }
        }
        if (selectedSlot < 0 || selectedState == null) return;

        runPlayerCommand(bot, "look up");
        bot.getInventory().setSelectedSlot(selectedSlot);
        runPlayerCommand(bot, "hotbar " + (selectedSlot + 1));
        world.setBlockState(placePos, selectedState, 3);
    }

    private static BlockState findSolidInventoryBlock(ServerPlayerEntity bot, BlockPos pos) {
        World world = world(bot);
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            var stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof net.minecraft.item.BlockItem blockItem)) continue;
            BlockState candidate = blockItem.getBlock().getDefaultState();
            if (!candidate.getCollisionShape(world, pos).isEmpty() && candidate.getFluidState().isEmpty()) return candidate;
        }
        return null;
    }

    private static boolean placeSupportedRedstoneBlock(ServerPlayerEntity bot, BlockPos pos, boolean lever) {
        World world = world(bot);
        if (!world.getBlockState(pos).isAir()) return false;
        BlockPos support = pos.south();
        if (world.getBlockState(support).getCollisionShape(world, support).isEmpty()) {
            BlockState supportBlock = findSolidInventoryBlock(bot, support);
            if (supportBlock == null) return false;
            world.setBlockState(support, supportBlock, 3);
        }
        if (world.getBlockState(support).getCollisionShape(world, support).isEmpty()) return false;
        world.setBlockState(pos, lever ? Blocks.LEVER.getDefaultState() : Blocks.STONE_BUTTON.getDefaultState(), 3);
        return true;
    }

    public static boolean tryJump(ServerPlayerEntity bot) {
        if (bot == null) return false;
        if (!isActive(bot)) { bot.jump(); return true; }
        BlockPos head = bot.getBlockPos().up();
        BlockState above = world(bot).getBlockState(head);
        if (above.isOf(Blocks.COBWEB) || above.getCollisionShape(world(bot), head).isEmpty()) return false;
        if (bot.isOnGround()) bot.jump();
        return true;
    }

    public static boolean escapeLeverHitbox(ServerPlayerEntity bot, LivingEntity target) {
        World world = world(bot);
        BlockPos base = bot.getBlockPos(), closest = null;
        double best = Double.MAX_VALUE;
        for (int x=-1;x<=1;x++) for (int y=0;y<=1;y++) for (int z=-1;z<=1;z++) {
            BlockPos pos=base.add(x,y,z);
            if (!isLeverOrButton(world.getBlockState(pos))) continue;
            double d=bot.squaredDistanceTo(Vec3d.ofCenter(pos));
            if(d<best){best=d;closest=pos;}
        }
        if(closest==null)return false;
        Vec3d away=new Vec3d(bot.getX()-closest.getX()-0.5,0,bot.getZ()-closest.getZ()-0.5);
        if(away.lengthSquared()<0.0001) away=new Vec3d(bot.getX()-target.getX(),0,bot.getZ()-target.getZ());
        if(away.lengthSquared()<0.0001) away=new Vec3d(1,0,0);
        away=away.normalize();
        Vec3d side=new Vec3d(-away.z,0,away.x);
        Vec3d[] choices={away,side,side.multiply(-1),away.add(side).normalize(),away.subtract(side).normalize(),away.multiply(-1)};
        for(Vec3d choice:choices){
            BlockPos dest=BlockPos.ofFloored(bot.getX()+choice.x*1.25,bot.getY(),bot.getZ()+choice.z*1.25);
            BlockPos head=dest.up();
            if(isLeverOrButton(world.getBlockState(dest))||isLeverOrButton(world.getBlockState(head))
                ||!world.getBlockState(dest).getCollisionShape(world,dest).isEmpty()
                ||!world.getBlockState(head).getCollisionShape(world,head).isEmpty())continue;
            Vec3d move=choice.normalize().multiply(0.24);
            bot.forwardSpeed=0; bot.sidewaysSpeed=0;
            bot.setVelocity(move.x,bot.getVelocity().y,move.z);
            bot.setSprinting(false);
            return true;
        }
        return true;
    }

    private static boolean hasFood(ServerPlayerEntity bot) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            if (bot.getInventory().getStack(i).get(DataComponentTypes.FOOD) != null) return true;
        }
        return false;
    }

    private static boolean startEating(ServerPlayerEntity bot) {
        if (bot.isUsingItem() && bot.getActiveItem() != null
            && bot.getActiveItem().get(DataComponentTypes.FOOD) != null) return true;
        if (bot.isUsingItem()) bot.stopUsingItem();
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            var stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty() || stack.get(DataComponentTypes.FOOD) == null
                || stack.isOf(Items.GOLDEN_APPLE) || stack.isOf(Items.ENCHANTED_GOLDEN_APPLE)) continue;
            int previous = bot.getInventory().getSelectedSlot();
            if (slot >= 9) {
                bot.getInventory().swapSlotWithHotbar(slot);
                slot = previous;
            }
            bot.getInventory().setSelectedSlot(slot);
            bot.interactionManager.interactItem(bot, world(bot),
                bot.getInventory().getStack(slot), Hand.MAIN_HAND);
            return bot.isUsingItem();
        }
        return false;
    }

    private static void selectBestMiningTool(ServerPlayerEntity bot, BlockState block) {
        int bestSlot = -1;
        float bestSpeed = -1.0f;
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            var stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty() || stack.get(DataComponentTypes.FOOD) != null) continue;
            float speed = stack.getMiningSpeedMultiplier(block);
            if (speed > bestSpeed) {
                bestSpeed = speed;
                bestSlot = slot;
            }
        }
        if (bestSlot < 0) return;
        if (bestSlot >= 9) {
            int selected = bot.getInventory().getSelectedSlot();
            bot.getInventory().swapSlotWithHotbar(bestSlot);
            bestSlot = selected;
        }
        bot.getInventory().setSelectedSlot(bestSlot);
    }

    private static boolean isMoleEnvironment(ServerPlayerEntity bot) {
        World world = bot.getEntityWorld();
        BlockPos origin = bot.getBlockPos();
        boolean underground = false;
        boolean nearbyWallOrGround = false;
        for (int x = -2; x <= 2; x++) {
            for (int y = -2; y <= 6; y++) {
                for (int z = -2; z <= 2; z++) {
                    BlockPos pos = origin.add(x, y, z);
                    BlockState block = world.getBlockState(pos);
                    if (block.isAir() || block.getCollisionShape(world, pos).isEmpty()) continue;
                    String id = Registries.BLOCK.getId(block.getBlock()).getPath();
                    boolean undergroundBlock = isProtectedMoleBlock(block) || id.contains("ore") || id.contains("deepslate")
                        || id.contains("andesite") || id.contains("diorite") || id.contains("granite")
                        || id.contains("tuff") || id.contains("calcite") || id.contains("dripstone")
                        || id.contains("netherrack") || id.contains("blackstone") || id.contains("basalt")
                        || id.contains("stone") || id.contains("gravel") || id.contains("dirt")
                        || id.contains("clay") || id.contains("terracotta");
                    if (undergroundBlock) underground = true;
                    if (Math.abs(x) <= 2 && Math.abs(z) <= 2 && y <= 2) nearbyWallOrGround = true;
                }
            }
        }
        boolean roofClose = false;
        for (int y = 1; y <= 6; y++) {
            BlockPos pos = origin.up(y);
            if (!world.getBlockState(pos).getCollisionShape(world, pos).isEmpty()) {
                roofClose = true;
                break;
            }
        }
        return underground && nearbyWallOrGround && roofClose;
    }

    private static boolean canUseWaterSetblock(ServerPlayerEntity bot) {
        BlockPos head = BlockPos.ofFloored(bot.getEyePos());
        if (world(bot).getBlockState(head).isOf(Blocks.COBWEB)
            || world(bot).getBlockState(bot.getBlockPos().up()).isOf(Blocks.COBWEB)
            || isPressurePlate(world(bot).getBlockState(bot.getBlockPos()))
            || isPressurePlate(world(bot).getBlockState(bot.getBlockPos().down()))) return false;
        HitResult hit = bot.raycast(4.0, 1.0f, false);
        if (hit.getType() == HitResult.Type.BLOCK && hit instanceof BlockHitResult blockHit
            && isLeverOrButton(world(bot).getBlockState(blockHit.getBlockPos()))) return false;
        return true;
    }

    private static boolean isProtectedMoleBlock(BlockState state) {
        String id = Registries.BLOCK.getId(state.getBlock()).getPath();
        return state.isOf(Blocks.OBSIDIAN) || state.isOf(Blocks.CRYING_OBSIDIAN)
            || state.isOf(Blocks.NETHER_WART_BLOCK) || state.isOf(Blocks.WARPED_WART_BLOCK)
            || id.endsWith("_wool");
    }

    private static boolean isDiggable(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        if (state.isAir() || state.getHardness(world, pos) < 0) return false;
        String id = Registries.BLOCK.getId(state.getBlock()).getPath();
        return !state.isOf(Blocks.OBSIDIAN) && !state.isOf(Blocks.CRYING_OBSIDIAN)
            && !state.isOf(Blocks.NETHER_WART_BLOCK) && !state.isOf(Blocks.WARPED_WART_BLOCK)
            && !id.endsWith("_wool");
    }

    private static boolean isLeverOrButton(BlockState state) {
        String id = Registries.BLOCK.getId(state.getBlock()).getPath();
        return id.endsWith("lever") || id.endsWith("_button");
    }

    private static BlockPos findAdjacentAirBesideSolid(ServerPlayerEntity bot, BlockPos head) {
        World world = world(bot);
        for (BlockPos side : new BlockPos[] { head.north(), head.south(), head.east(), head.west() }) {
            if (world.getBlockState(side).isAir() && !world.getBlockState(side.up()).isAir()
                || world.getBlockState(side).isAir() && !world.getBlockState(side.down()).isAir()) return side;
        }
        return null;
    }

    private static boolean isPressurePlate(BlockState state) {
        return Registries.BLOCK.getId(state.getBlock()).getPath().endsWith("_pressure_plate");
    }

    private static boolean isTargetCaughtByLeverHitbox(LivingEntity target) {
        World world = target.getEntityWorld();
        BlockPos feet = target.getBlockPos();
        BlockPos head = BlockPos.ofFloored(target.getEyePos());
        // Only a side-mounted lever/button hitbox counts here. A lever occupying
        // the intended head cell is the trigger for the normal delayed water sequence.
        for (BlockPos center : new BlockPos[] { feet, feet.up(), head }) {
            for (BlockPos side : new BlockPos[] {
                center.north(), center.south(), center.east(), center.west()
            }) {
                if (isLeverOrButton(world.getBlockState(side))) return true;
            }
        }
        return false;
    }

    private static void selectHotbarItem(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int slot = 0; slot < 9; slot++) {
            if (bot.getInventory().getStack(slot).isOf(item)) {
                bot.getInventory().setSelectedSlot(slot);
                return;
            }
        }
    }

    private static void stopMining(ServerPlayerEntity bot, State state) {
        if (state.miningPos != null) {
            runPlayerCommand(bot, "stop");
            state.miningPos = null;
        }
        state.mineOneBlock = false;
    }

    private static void aimAt(ServerPlayerEntity bot, BlockPos pos) {
        Vec3d from = bot.getEyePos();
        Vec3d to = Vec3d.ofCenter(pos);
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        bot.setYaw(MathHelper.wrapDegrees(yaw));
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
    }

    private static World world(ServerPlayerEntity bot) {
        return bot.getEntityWorld();
    }

    private static void runPlayerCommand(ServerPlayerEntity bot, String action) {
        ServerWorld world = (ServerWorld) bot.getEntityWorld();
        try {
            world.getServer().getCommandManager().getDispatcher().execute(
                "player " + bot.getName().getString() + " " + action,
                world.getServer().getCommandSource()
            );
        } catch (CommandSyntaxException exception) {
            // Carpet's fake-player command is optional at runtime; normal combat remains available.
        }
    }
}
