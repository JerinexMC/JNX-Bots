package com.jerinex.bot.bot;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.boss.dragon.phase.PhaseType;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.mob.EndermanEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Dedicated End encounter state machine. It owns the bot's tick while an End
 * fight is active so the ordinary nearest-player combat loop cannot interrupt
 * crystal clearing or attack the dragon before its healing crystals are gone.
 */
public final class EndFightController {
    private enum Stage { CRYSTALS, DRAGON, EGG_PVP }
    private static final Map<UUID, State> STATES = new HashMap<>();
    private enum Role { PILLAR, BOW, PVP }
    private static final Map<UUID, Role> ROLES = new HashMap<>();
    private static final Map<UUID, Integer> PILLAR_INDEX = new HashMap<>();
    private static final java.util.Set<UUID> ROLE_MEMBERS = new java.util.HashSet<>();
    private static final java.util.Random RANDOM = new java.util.Random();
    private static final int SEARCH_RADIUS = 512;

    private static final class State {
        Stage stage = Stage.CRYSTALS;
        UUID crystal;
        BlockPos crystalPos;
        BlockPos pillarBase;
        BlockPos eggGuess;
        int towerCooldown;
        int windChargeCooldown;
        int windChargeAttempts;
        int windChargeSlot = -1;
        int windChargePreviousSlot = -1;
        int windChargeSourceSlot = -1;
        boolean windChargeSwapped;
        int coverCooldown;
        int bowCharge;
        int bowCooldown;
        int targetSearchCooldown;
        int eggSearchCooldown;
        int lostCrystalTicks;
        int foodCooldown;
        int pvpRepath;
        UUID pvpTarget;
        boolean dragonSeen;
        boolean undergroundAttempted;
        boolean undergroundRoute;
        int undergroundTicks;
        long lastStageTick;
        int attackCooldown;
        int bowStartDelay = RANDOM.nextInt(41);
        int bowChargeGoal = 20 + RANDOM.nextInt(11);
        int bowReleaseCooldown = RANDOM.nextInt(16);
        int roleIndex;
        boolean perchDragonAttacker;
        int bowMovementTicks;
        int bowMovementMode;
        int bowMovementSign = 1;
    }

    private EndFightController() {}

    /** @return true when this controller owns this bot's AI tick. */
    public static boolean tick(ServerPlayerEntity bot, MinecraftServer server, long tick) {
        if (bot == null || !(bot.getEntityWorld() instanceof ServerWorld world)
            || !world.getRegistryKey().equals(World.END)) {
            STATES.remove(bot == null ? new UUID(0L, 0L) : bot.getUuid());
            return false;
        }

        assignRoles(world);
        State state = STATES.computeIfAbsent(bot.getUuid(), ignored -> new State());
        state.roleIndex = PILLAR_INDEX.getOrDefault(bot.getUuid(), 0);
        if (state.attackCooldown > 0) state.attackCooldown--;
        List<? extends EnderDragonEntity> dragons = world.getAliveEnderDragons();
        EnderDragonEntity dragon = dragons.isEmpty() ? null : dragons.get(0);
        if (dragon != null) state.dragonSeen = true;

        // Crystal-duty bots only defend themselves when recently attacked.
        // They must not abandon the crystal objective to initiate ordinary PvP.
        Role assignedRole = ROLES.getOrDefault(bot.getUuid(), Role.PVP);
        if (state.stage == Stage.CRYSTALS && (assignedRole == Role.PILLAR || assignedRole == Role.BOW)) {
            LivingEntity attacker = BotAiController.getRecentAttacker(bot, LivingEntity.class, 80L);
            if (attacker instanceof ServerPlayerEntity && attacker.isAlive() && !bot.isTeammate(attacker)
                && bot.squaredDistanceTo(attacker) <= 144.0) {
                tickTargetPvp(bot, state, attacker);
                return true;
            }
        }

        if (state.stage != Stage.EGG_PVP) {
            List<EndCrystalEntity> crystals = world.getEntitiesByClass(
                EndCrystalEntity.class, new Box(bot.getBlockPos()).expand(SEARCH_RADIUS),
                EndCrystalEntity::isAlive);
            if (state.stage == Stage.CRYSTALS) {
                if (!crystals.isEmpty()) {
                    Role role = ROLES.getOrDefault(bot.getUuid(), Role.PVP);
                    if (role == Role.PILLAR) tickCrystals(bot, world, state, crystals, tick);
                    else if (role == Role.BOW) tickCrystalBow(bot, state, crystals, tick);
                    else tickPlayerPvp(bot, state, 18.0);
                    return true;
                }
                state.stage = Stage.DRAGON;
                state.lastStageTick = tick;
                state.crystal = null;
                state.crystalPos = null;
            }
            if (state.stage == Stage.DRAGON) {
                if (dragon == null && state.dragonSeen) {
                    state.stage = Stage.EGG_PVP;
                    state.lastStageTick = tick;
                    bot.stopUsingItem();
                    CartPvpController.reset(bot);
                    MaceController.resetDragonPerch(bot, server);
                    state.eggGuess = bot.getBlockPos();
                } else if (dragon != null) {
                    tickDragon(bot, server, state, dragon, tick);
                    return true;
                } else {
                    // Do not hijack ordinary End exploration before a dragon has
                    // actually been observed in this encounter.
                    STATES.remove(bot.getUuid());
                    return false;
                }
            }
        }

        if (state.stage == Stage.EGG_PVP) {
            tickEggPvp(bot, world, state, tick);
            return true;
        }
        return true;
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot != null) {
            STATES.remove(bot.getUuid());
            ROLES.remove(bot.getUuid());
            PILLAR_INDEX.remove(bot.getUuid());
            ROLE_MEMBERS.remove(bot.getUuid());
        }
    }

    private static void assignRoles(ServerWorld world) {
        List<ServerPlayerEntity> members = BotManager.all().stream()
            .filter(candidate -> candidate != null && candidate.isAlive()
                && candidate.getEntityWorld() == world)
            .sorted(java.util.Comparator.comparing(candidate -> candidate.getUuid().toString()))
            .toList();
        java.util.Set<UUID> current = members.stream().map(ServerPlayerEntity::getUuid)
            .collect(java.util.stream.Collectors.toSet());
        if (current.equals(ROLE_MEMBERS)) return;
        ROLES.clear();
        PILLAR_INDEX.clear();
        ROLE_MEMBERS.clear();
        ROLE_MEMBERS.addAll(current);
        int pillarCount = Math.min(3, members.size());
        int bowCount = members.size() <= pillarCount ? 0
            : Math.min(members.size() - pillarCount, 2 + RANDOM.nextInt(4));
        for (int i = 0; i < members.size(); i++) {
            UUID id = members.get(i).getUuid();
            if (i < pillarCount) {
                ROLES.put(id, Role.PILLAR);
                PILLAR_INDEX.put(id, i);
            } else if (i < pillarCount + bowCount) {
                ROLES.put(id, Role.BOW);
            } else {
                ROLES.put(id, Role.PVP);
            }
        }
    }

    private static void tickPlayerPvp(ServerPlayerEntity bot, State state, double radius) {
        LivingEntity target = nearestEnemy(bot, radius);
        if (target == null) {
            bot.stopUsingItem();
            return;
        }
        tickTargetPvp(bot, state, target);
    }

    /** Full existing combat stack, used when a crystal-duty bot is attacked. */
    private static void tickTargetPvp(ServerPlayerEntity bot, State state, LivingEntity target) {
        face(bot, target.getEyePos());
        // Reuse the real combat action controllers while End Fight owns the tick;
        // this prevents End PvP from degrading to sword-only fixed-interval swings.
        if (TrappedTargetBowController.tick(bot, target)) return;
        if (PearlPvpController.tick(bot, target, BotAiController.currentTick())) return;
        if (MaceController.tick(bot, target, BotAiController.currentTick(), ((ServerWorld) bot.getEntityWorld()).getServer())) return;
        if (CartPvpController.tick(bot, target, BotAiController.currentTick())) return;
        if (bot.squaredDistanceTo(target) <= 16.0) {
            if (state.attackCooldown == 0) {
                equip(bot, Items.NETHERITE_SWORD, Items.DIAMOND_SWORD, Items.IRON_SWORD,
                    Items.STONE_SWORD, Items.WOODEN_SWORD);
                bot.attack(target);
                bot.swingHand(Hand.MAIN_HAND);
                state.attackCooldown = 8 + RANDOM.nextInt(5);
            }
        } else moveToward(bot, entityPos(target), 0.36);
    }

    private static void tickCrystalBow(ServerPlayerEntity bot, State state,
                                       List<EndCrystalEntity> crystals, long tick) {
        if (state.bowReleaseCooldown > 0) state.bowReleaseCooldown--;
        if (state.bowStartDelay > 0) {
            state.bowStartDelay--;
            return;
        }
        EndCrystalEntity crystal = crystals.stream()
            .min(java.util.Comparator.comparingDouble(bot::squaredDistanceTo)).orElse(null);
        if (crystal == null) return;
        equip(bot, Items.BOW);
        face(bot, crystal.getEyePos());
        if (!bot.getMainHandStack().isOf(Items.BOW) || state.bowReleaseCooldown > 0) return;
        if (!bot.isUsingItem()) {
            bot.setCurrentHand(Hand.MAIN_HAND);
            state.bowCharge = 0;
        } else if (++state.bowCharge >= state.bowChargeGoal) {
            bot.stopUsingItem();
            state.bowCharge = 0;
            state.bowReleaseCooldown = 12 + RANDOM.nextInt(13);
            state.bowChargeGoal = 20 + RANDOM.nextInt(11);
        }
    }

    private static void tickCrystals(ServerPlayerEntity bot, ServerWorld world, State state,
                                    List<EndCrystalEntity> crystals, long tick) {
        if (state.bowCooldown > 0) state.bowCooldown--;
        if (state.coverCooldown > 0) state.coverCooldown--;

        EndCrystalEntity crystal = findCrystal(world, state, crystals);
        if (crystal == null) return;
        state.crystal = crystal.getUuid();
        state.crystalPos = crystal.getBlockPos();

        // Identify the obsidian pillar below this crystal; the bot climbs beside
        // it using real block placements rather than shooting from the ground.
        if (state.pillarBase == null || !world.getBlockState(state.pillarBase).isOf(Blocks.OBSIDIAN)) {
            state.pillarBase = findPillarBase(world, state.crystalPos);
        }
        if (state.pillarBase == null) {
            // Keep searching locally rather than pretending a ground shot succeeded.
            moveToward(bot, Vec3d.ofCenter(state.crystalPos).add(0, -1.0, 0), 0.24);
            return;
        }

        double horizontal = horizontalDistance(bot.getX(), bot.getZ(),
            state.pillarBase.getX() + 0.5, state.pillarBase.getZ() + 0.5);
        int targetY = state.crystalPos.getY() - 2;
        if (horizontal > 1.15) {
            Vec3d fromPillar = new Vec3d(bot.getX() - (state.pillarBase.getX() + 0.5), 0.0,
                bot.getZ() - (state.pillarBase.getZ() + 0.5));
            if (fromPillar.lengthSquared() < 1.0E-5) fromPillar = new Vec3d(1.0, 0.0, 0.0);
            Vec3d staging = Vec3d.ofCenter(state.pillarBase).add(fromPillar.normalize().multiply(0.92));
            moveToward(bot, staging, 0.28);
            return;
        }

        if (bot.getY() < targetY - 0.2) {
            towerUp(bot, world, state, tick);
            return;
        }

        restoreWindChargeSelection(bot, state);
        // Build a short blast shield on the side facing the crystal before the shot.
        if (state.coverCooldown == 0 && buildCrystalCover(bot, world, state)) {
            state.coverCooldown = 4;
            return;
        }

        if (bot.isUsingItem() && !bot.getActiveItem().isOf(Items.BOW)) bot.stopUsingItem();
        equip(bot, Items.BOW);
        face(bot, Vec3d.ofCenter(state.crystalPos));
        if (!bot.getMainHandStack().isOf(Items.BOW) || state.bowCooldown > 0) return;
        if (!bot.isUsingItem()) {
            bot.setCurrentHand(Hand.MAIN_HAND);
            state.bowCharge = 0;
            return;
        }
        state.bowCharge++;
        if (state.bowCharge >= 20) {
            // stopUsingItem invokes the vanilla bow release path on the server.
            bot.stopUsingItem();
            state.bowCharge = 0;
            state.bowCooldown = 12;
        }
    }

    private static EndCrystalEntity findCrystal(ServerWorld world, State state, List<EndCrystalEntity> crystals) {
        if (state.crystal != null) {
            for (EndCrystalEntity crystal : crystals) {
                if (crystal.getUuid().equals(state.crystal)) return crystal;
            }
        }
        List<EndCrystalEntity> ordered = crystals.stream()
            .sorted(java.util.Comparator.comparing(crystal -> crystal.getUuid().toString())).toList();
        return ordered.get(Math.floorMod(state.roleIndex, ordered.size()));
    }

    private static BlockPos findPillarBase(ServerWorld world, BlockPos crystal) {
        for (int y = crystal.getY() - 1; y >= world.getBottomY(); y--) {
            BlockPos pos = new BlockPos(crystal.getX(), y, crystal.getZ());
            if (world.getBlockState(pos).isOf(Blocks.OBSIDIAN)) {
                while (y > world.getBottomY()
                    && world.getBlockState(new BlockPos(crystal.getX(), y - 1, crystal.getZ())).isOf(Blocks.OBSIDIAN)) y--;
                return new BlockPos(crystal.getX(), y, crystal.getZ());
            }
        }
        return null;
    }

    private static void towerUp(ServerPlayerEntity bot, ServerWorld world, State state, long tick) {
        if (state.towerCooldown > 0) {
            state.towerCooldown--;
            return;
        }
        // Use a limited sequence of wall-directed wind charges before falling
        // back to the reliable jump/place tower. Keep the original hotbar slot
        // and source slot so the inventory can be restored after the climb.
        if (state.windChargeAttempts < 3 && state.windChargeCooldown <= 0 && bot.isOnGround()) {
            int chargeSlot = findWindChargeSlot(bot);
            if (chargeSlot >= 0) {
                if (state.windChargeSlot < 0) {
                    state.windChargePreviousSlot = bot.getInventory().getSelectedSlot();
                    state.windChargeSourceSlot = chargeSlot;
                    state.windChargeSwapped = chargeSlot >= 9;
                    if (state.windChargeSwapped) {
                        bot.getInventory().swapSlotWithHotbar(chargeSlot);
                        state.windChargeSlot = state.windChargePreviousSlot;
                    } else {
                        state.windChargeSlot = chargeSlot;
                    }
                }
                bot.getInventory().setSelectedSlot(state.windChargeSlot);
                Vec3d towardPillar = new Vec3d(state.pillarBase.getX() + 0.5 - bot.getX(),
                    0.0, state.pillarBase.getZ() + 0.5 - bot.getZ());
                if (towardPillar.lengthSquared() > 1.0E-5) {
                    float yaw = (float)(Math.toDegrees(Math.atan2(-towardPillar.x, towardPillar.z)));
                    bot.setYaw(yaw);
                    bot.setHeadYaw(yaw);
                }
                bot.setPitch(77.0f);
                bot.jump();
                var result = bot.interactionManager.interactItem(bot, world,
                    bot.getMainHandStack(), Hand.MAIN_HAND);
                if (result.isAccepted()) {
                    state.windChargeAttempts++;
                    state.windChargeCooldown = 10;
                    state.towerCooldown = 3;
                    return;
                }
                state.windChargeCooldown = 5;
            }
        }
        if (state.windChargeCooldown > 0) state.windChargeCooldown--;
        if (bot.isOnGround()) {
            // Start each tower step with a genuine jump; place the next block only
            // once the bot has risen into the next block-space.
            bot.jump();
            bot.setVelocity(0.0, Math.max(bot.getVelocity().y, 0.42), 0.0);
            state.towerCooldown = 1;
            return;
        }
        if (bot.getVelocity().y <= 0.0) return;
        BlockPos feet = bot.getBlockPos();
        BlockPos place = feet.down();
        if (feet.getY() <= state.pillarBase.getY() + 1 || !world.getBlockState(place).isReplaceable()) {
            return;
        }
        int slot = findBuildingBlock(bot, world, place);
        if (slot < 0) return;
        PlayerInventory inventory = bot.getInventory();
        ItemStack stack = inventory.getStack(slot);
        BlockState block = ((BlockItem) stack.getItem()).getBlock().getDefaultState();
        if (!block.isFullCube(world, place) || !world.getBlockState(place).isReplaceable()) return;
        if (world.setBlockState(place, block, 3)) {
            BotPlacedBlockTracker.record(world, place);
            stack.decrement(1);
            inventory.markDirty();
            bot.playerScreenHandler.sendContentUpdates();
            bot.jump();
            bot.setVelocity(0.0, Math.max(bot.getVelocity().y, 0.42), 0.0);
            state.towerCooldown = 2;
        }
    }

    private static boolean buildCrystalCover(ServerPlayerEntity bot, ServerWorld world, State state) {
        BlockPos feet = bot.getBlockPos();
        Vec3d toward = Vec3d.ofCenter(state.crystalPos).subtract(entityPos(bot));
        int towardX = Math.abs(toward.x) >= Math.abs(toward.z) ? (toward.x >= 0 ? 1 : -1) : 0;
        int towardZ = towardX == 0 ? (toward.z >= 0 ? 1 : -1) : 0;
        // Put the first blast shield on the side, not directly in the bow's line.
        int dx = -towardZ;
        int dz = towardX;
        BlockPos cover = feet.add(dx, 1, dz);
        if (!world.getBlockState(cover).isReplaceable()) return false;
        int slot = findBuildingBlock(bot, world, cover);
        if (slot < 0) return false;
        PlayerInventory inv = bot.getInventory();
        ItemStack stack = inv.getStack(slot);
        BlockState block = ((BlockItem) stack.getItem()).getBlock().getDefaultState();
        if (!block.isFullCube(world, cover)) return false;
        if (!world.setBlockState(cover, block, 3)) return false;
        BotPlacedBlockTracker.record(world, cover);
        stack.decrement(1);
        inv.markDirty();
        bot.playerScreenHandler.sendContentUpdates();
        return true;
    }

    private static void tickDragon(ServerPlayerEntity bot, MinecraftServer server, State state,
                                   EnderDragonEntity dragon, long tick) {
        if (state.foodCooldown > 0) state.foodCooldown--;
        Role role = ROLES.getOrDefault(bot.getUuid(), Role.PVP);
        boolean perching = isPerching(dragon);
        LivingEntity recentAttacker = BotAiController.getRecentAttacker(bot, LivingEntity.class, 80L);
        if (recentAttacker != null && (recentAttacker instanceof ServerPlayerEntity
            || recentAttacker instanceof EndermanEntity) && !bot.isTeammate(recentAttacker)
            && bot.squaredDistanceTo(recentAttacker) <= 144.0) {
            bot.stopUsingItem();
            face(bot, recentAttacker.getEyePos());
            if (bot.squaredDistanceTo(recentAttacker) <= 16.0) {
                if (state.attackCooldown == 0) {
                    equip(bot, Items.NETHERITE_SWORD, Items.DIAMOND_SWORD, Items.IRON_SWORD,
                        Items.STONE_SWORD, Items.WOODEN_SWORD);
                    bot.attack(recentAttacker);
                    bot.swingHand(Hand.MAIN_HAND);
                    state.attackCooldown = 8 + RANDOM.nextInt(5);
                }
            } else moveToward(bot, entityPos(recentAttacker), 0.28);
            return;
        }
        if (bot.getHealth() <= 10.0f && state.foodCooldown == 0 && eatIfAvailable(bot)) {
            state.foodCooldown = 30;
            return;
        }

        if (perching) {
            state.perchDragonAttacker = (bot.getUuid().hashCode() & 1) == 0;
            if (!state.perchDragonAttacker) {
                tickPlayerPvp(bot, state, 18.0);
                return;
            }
            if (CartPvpController.tick(bot, dragon, tick)) return;
            MaceController.tickDragonPerch(bot, dragon, tick, server, true);
            bot.stopUsingItem();
            if (bot.squaredDistanceTo(dragon) <= 25.0) {
                equip(bot, Items.DIAMOND_SWORD, Items.NETHERITE_SWORD, Items.IRON_SWORD,
                    Items.STONE_SWORD, Items.WOODEN_SWORD, Items.GOLDEN_SWORD);
                face(bot, entityPos(dragon).add(0, dragon.getHeight() * 0.55, 0));
                if (bot.squaredDistanceTo(dragon) <= 16.0) {
                    if (state.attackCooldown == 0) {
                        bot.attack(dragon);
                        bot.swingHand(Hand.MAIN_HAND);
                        state.attackCooldown = 8 + RANDOM.nextInt(5);
                    }
                } else moveToward(bot, entityPos(dragon), 0.32);
            } else moveToward(bot, entityPos(dragon), 0.30);
            return;
        }

        // Only the small randomly selected bow squad shoots the airborne dragon.
        // Everyone else keeps fighting nearby opponents instead of synchronizing.
        if (role != Role.BOW) {
            tickPlayerPvp(bot, state, 18.0);
            return;
        }
        if (state.bowStartDelay > 0) {
            state.bowStartDelay--;
            return;
        }
        // Aim first so the strafing vectors are relative to the dragon, not
        // yesterday's yaw. Then keep moving throughout the full bow charge.
        equip(bot, Items.BOW);
        Vec3d aim = entityPos(dragon).add(0,
            dragon.getHeight() * 0.62 + Math.min(2.0, bot.squaredDistanceTo(dragon) * 0.0025), 0);
        face(bot, aim);
        applyDragonBowMovement(bot, state);
        if (!bot.getMainHandStack().isOf(Items.BOW)) {
            moveToward(bot, entityPos(dragon), 0.22);
            return;
        }
        if (!bot.isUsingItem()) {
            bot.setCurrentHand(Hand.MAIN_HAND);
            state.bowCharge = 0;
        } else if (++state.bowCharge >= state.bowChargeGoal) {
            bot.stopUsingItem();
            state.bowCharge = 0;
            state.bowStartDelay = 4 + RANDOM.nextInt(21);
            state.bowChargeGoal = 20 + RANDOM.nextInt(11);
        }
    }

    /**
     * Vary dragon-bow footwork while charging and releasing. Every requested
     * direction passes the same wall/corner/void safety test as normal movement.
     */
    private static void applyDragonBowMovement(ServerPlayerEntity bot, State state) {
        if (state.bowMovementTicks <= 0) {
            // No idle mode: every pattern contains actual directional movement.
            state.bowMovementMode = RANDOM.nextInt(12);
            state.bowMovementSign = RANDOM.nextBoolean() ? 1 : -1;
            state.bowMovementTicks = 12 + RANDOM.nextInt(17);
        }
        state.bowMovementTicks--;
        int mode = state.bowMovementMode;
        double yaw = Math.toRadians(bot.getYaw());
        Vec3d forward = new Vec3d(-Math.sin(yaw), 0.0, Math.cos(yaw));
        Vec3d left = new Vec3d(-forward.z, 0.0, forward.x).multiply(state.bowMovementSign);
        Vec3d desired = switch (mode) {
            case 0, 1 -> left;
            case 2 -> left.multiply(-1.0);
            case 3, 4 -> forward;
            case 5 -> forward.multiply(-1.0);
            case 6, 7 -> forward.add(left).normalize();
            case 8 -> forward.subtract(left).normalize();
            case 9 -> forward.multiply(-1.0).add(left).normalize();
            case 10 -> forward.multiply(-1.0).subtract(left).normalize();
            default -> left;
        };
        boolean sneak = mode == 3 || mode == 6 || mode == 9;
        bot.setSneaking(sneak);
        Vec3d safe = chooseSafeDirection(bot, desired);
        if (safe == null) {
            // Try the opposite lateral lane before stopping; never walk blindly
            // toward the void just to preserve a strafe animation.
            safe = chooseSafeDirection(bot, left.multiply(-1.0));
        }
        if (safe == null) {
            bot.setVelocity(bot.getVelocity().x * 0.35, bot.getVelocity().y, bot.getVelocity().z * 0.35);
            bot.setSprinting(false);
            return;
        }
        bot.setSprinting(!sneak);
        double horizontalSpeed = bot.isOnGround() ? 0.27 : 0.24;
        Vec3d current = bot.getVelocity();
        bot.setVelocity(current.x * 0.35 + safe.x * horizontalSpeed * 0.65,
            current.y, current.z * 0.35 + safe.z * horizontalSpeed * 0.65);
        if ((mode == 7 || mode == 8) && bot.isOnGround() && hasSafeStep(bot, safe, 0.8)) {
            bot.jump();
        }
    }

    private static boolean isPerching(EnderDragonEntity dragon) {
        var type = dragon.getPhaseManager().getCurrent().getType();
        return type == PhaseType.SITTING_SCANNING
            || type == PhaseType.SITTING_ATTACKING
            || type == PhaseType.SITTING_FLAMING;
    }

    private static void tickEggPvp(ServerPlayerEntity bot, ServerWorld world, State state, long tick) {
        if (state.eggSearchCooldown > 0) state.eggSearchCooldown--;
        if (state.targetSearchCooldown > 0) state.targetSearchCooldown--;
        BlockPos egg = null;
        if (state.eggSearchCooldown == 0) {
            state.eggSearchCooldown = 30;
            egg = findEgg(world, bot.getBlockPos(), 48);
        }
        if (egg != null) {
            state.eggGuess = egg;
            double distance = bot.squaredDistanceTo(Vec3d.ofCenter(egg));
            if (distance <= 64.0) {
                // Nearby bots contest the egg; defend the immediate area and try
                // the torch-under-egg collection route when the egg is exposed.
                LivingEntity threat = nearestEnemy(bot, 12.0);
                if (threat != null) {
                    face(bot, threat.getEyePos());
                    if (bot.squaredDistanceTo(threat) <= 16.0) {
                        equip(bot, Items.NETHERITE_SWORD, Items.DIAMOND_SWORD, Items.IRON_SWORD);
                        if (state.attackCooldown == 0) {
                            bot.attack(threat);
                            bot.swingHand(Hand.MAIN_HAND);
                            state.attackCooldown = 8 + RANDOM.nextInt(5);
                        }
                    } else moveToward(bot, entityPos(threat), 0.30);
                    return;
                }
                if (tryTorchEgg(bot, world, egg, state)) return;
                if (distance > 2.5) moveToward(bot, Vec3d.ofCenter(egg), 0.26);
                else {
                    // Mine the egg only after reaching its vicinity.
                    bot.setSneaking(true);
                    bot.setPitch(45.0f);
                    world.breakBlock(egg, true, bot);
                }
                return;
            }
        } else {
            // Deliberately imperfect search: each bot samples a local direction
            // and advances in stages rather than receiving a global egg coordinate.
            if (state.eggGuess == null || bot.squaredDistanceTo(Vec3d.ofCenter(state.eggGuess)) < 36.0) {
                state.eggGuess = bot.getBlockPos().add(
                    java.util.concurrent.ThreadLocalRandom.current().nextInt(49) - 24, 0,
                    java.util.concurrent.ThreadLocalRandom.current().nextInt(49) - 24);
            }
            moveToward(bot, Vec3d.ofCenter(state.eggGuess), 0.22);
        }

        // Far from the egg, fight nearby players/bots instead of all converging on it.
        LivingEntity target = nearestEnemy(bot, 18.0);
        if (target != null) {
            face(bot, target.getEyePos());
            double d = bot.squaredDistanceTo(target);
            if (d <= 16.0) {
                equip(bot, Items.NETHERITE_SWORD, Items.DIAMOND_SWORD, Items.IRON_SWORD,
                    Items.STONE_SWORD, Items.WOODEN_SWORD);
                if (state.attackCooldown == 0) {
                    bot.attack(target);
                    bot.swingHand(Hand.MAIN_HAND);
                    state.attackCooldown = 8 + RANDOM.nextInt(5);
                }
            } else moveToward(bot, entityPos(target), 0.30);
        } else bot.setSneaking(false);
    }

    private static boolean tryTorchEgg(ServerPlayerEntity bot, ServerWorld world, BlockPos egg, State state) {
        if (!state.undergroundAttempted) {
            state.undergroundAttempted = true;
            // Only some bots commit to the underground/torch route; others contest
            // the surface approach so the group does not behave identically.
            state.undergroundRoute = java.util.concurrent.ThreadLocalRandom.current().nextInt(100) < 35;
        }
        if (!state.undergroundRoute) return false;

        // Dig a real descending tunnel and approach the egg's underside instead
        // of simply teleporting or assuming its exact position from far away.
        double horizontal = horizontalDistance(bot.getX(), bot.getZ(), egg.getX() + 0.5, egg.getZ() + 0.5);
        if (horizontal > 1.6 || bot.getY() > egg.getY() - 2.0) {
            bot.setSneaking(true);
            BlockPos feet = bot.getBlockPos();
            for (BlockPos dig : List.of(feet, feet.up(), feet.down())) {
                if (!world.getBlockState(dig).isAir()
                    && !world.getBlockState(dig).isOf(Blocks.BEDROCK)
                    && !world.getBlockState(dig).isOf(Blocks.END_PORTAL_FRAME)) {
                    world.breakBlock(dig, true, bot);
                }
            }
            Vec3d target = new Vec3d(egg.getX() + 0.5, bot.getY(), egg.getZ() + 0.5);
            moveToward(bot, target, 0.13);
            if (bot.getY() > egg.getY() - 2.0) {
                Vec3d velocity = bot.getVelocity();
                bot.setVelocity(velocity.x, -0.12, velocity.z);
            }
            if (++state.undergroundTicks > 240) state.undergroundRoute = false;
            return state.undergroundRoute;
        }

        BlockPos support = egg.down();
        BlockPos floor = support.down();
        int torchSlot = findItem(bot, Items.TORCH);
        if (torchSlot >= 0 && world.getBlockState(support).isSolidBlock(world, support)
            && world.getBlockState(floor).isSolidBlock(world, floor)) {
            // Replace the egg's support with a torch so the egg falls and can be
            // collected from the tunnel underneath.
            world.breakBlock(support, false, bot);
            equip(bot, Items.TORCH);
            if (world.setBlockState(support, Blocks.TORCH.getDefaultState(), 3)) {
                bot.getMainHandStack().decrement(1);
                bot.getInventory().markDirty();
                bot.playerScreenHandler.sendContentUpdates();
            }
        } else if (world.getBlockState(support).isSolidBlock(world, support)) {
            world.breakBlock(support, true, bot);
        }
        return true;
    }

    private static BlockPos findEgg(ServerWorld world, BlockPos center, int radius) {
        for (BlockPos pos : BlockPos.iterateOutwards(center, radius, 16, radius)) {
            if (world.getBlockState(pos).isOf(Blocks.DRAGON_EGG)) return pos.toImmutable();
        }
        return null;
    }

    private static LivingEntity nearestEnemy(ServerPlayerEntity bot, double radius) {
        return bot.getEntityWorld().getEntitiesByClass(LivingEntity.class,
            new Box(bot.getBlockPos()).expand(radius),
            entity -> entity != bot && entity.isAlive() && !bot.isTeammate(entity)
                && entity instanceof ServerPlayerEntity)
            .stream().min((a, b) -> Double.compare(bot.squaredDistanceTo(a), bot.squaredDistanceTo(b)))
            .orElse(null);
    }

    private static boolean eatIfAvailable(ServerPlayerEntity bot) {
        int slot = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (stack.isOf(Items.ENCHANTED_GOLDEN_APPLE) || stack.isOf(Items.GOLDEN_APPLE)
                || stack.isOf(Items.COOKED_BEEF) || stack.isOf(Items.COOKED_PORKCHOP)
                || stack.isOf(Items.COOKED_CHICKEN) || stack.isOf(Items.GOLDEN_CARROT)) { slot = i; break; }
        }
        if (slot < 0) return false;
        equipSlot(bot, slot);
        if (!bot.isUsingItem()) bot.setCurrentHand(Hand.MAIN_HAND);
        return true;
    }

    private static void restoreWindChargeSelection(ServerPlayerEntity bot, State state) {
        if (state.windChargeSlot < 0) return;
        if (state.windChargeSwapped && state.windChargeSourceSlot >= 9
            && state.windChargeSourceSlot < bot.getInventory().size()) {
            bot.getInventory().swapSlotWithHotbar(state.windChargeSourceSlot);
        }
        if (state.windChargePreviousSlot >= 0) {
            bot.getInventory().setSelectedSlot(state.windChargePreviousSlot);
        }
        state.windChargeSlot = -1;
        state.windChargeSourceSlot = -1;
        state.windChargePreviousSlot = -1;
        state.windChargeSwapped = false;
    }

    private static int findWindChargeSlot(ServerPlayerEntity bot) {
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            if (bot.getInventory().getStack(slot).isOf(Items.WIND_CHARGE)) return slot;
        }
        return -1;
    }

    private static int findBuildingBlock(ServerPlayerEntity bot, ServerWorld world, BlockPos pos) {
        for (int i = 0; i < 36; i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem item)) continue;
            BlockState state = item.getBlock().getDefaultState();
            if (!state.isFullCube(world, pos) || item.getBlock() == Blocks.TNT
                || item.getBlock() == Blocks.MAGMA_BLOCK || item.getBlock() == Blocks.CACTUS) continue;
            return i;
        }
        return -1;
    }

    private static int findItem(ServerPlayerEntity bot, Item item) {
        for (int i = 0; i < 36; i++) if (bot.getInventory().getStack(i).isOf(item)) return i;
        return -1;
    }

    private static void equip(ServerPlayerEntity bot, Item... items) {
        for (Item item : items) {
            int slot = findItem(bot, item);
            if (slot >= 0) { equipSlot(bot, slot); return; }
        }
    }

    private static void equipSlot(ServerPlayerEntity bot, int slot) {
        if (slot >= 9) {
            bot.getInventory().swapSlotWithHotbar(slot);
            slot = bot.getInventory().getSelectedSlot();
        }
        bot.getInventory().setSelectedSlot(slot);
    }

    private static void moveToward(ServerPlayerEntity bot, Vec3d target, double speed) {
        Vec3d delta = new Vec3d(target.x - bot.getX(), 0.0, target.z - bot.getZ());
        if (delta.lengthSquared() < 0.01) return;
        Vec3d direction = delta.normalize();
        Vec3d chosen = chooseSafeDirection(bot, direction);
        if (chosen == null) {
            bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
            bot.setSprinting(false);
            return;
        }
        bot.setSprinting(true);
        bot.setVelocity(chosen.x * speed, bot.getVelocity().y, chosen.z * speed);
        face(bot, new Vec3d(bot.getX() + chosen.x, bot.getEyeY(), bot.getZ() + chosen.z));
    }

    /**
     * Rejects movement vectors that lead into a wall, corner, unsupported edge,
     * or void. If the desired direction is blocked, test lateral alternatives.
     */
    private static Vec3d chooseSafeDirection(ServerPlayerEntity bot, Vec3d desired) {
        Vec3d side = new Vec3d(-desired.z, 0.0, desired.x);
        List<Vec3d> candidates = List.of(desired, side, side.multiply(-1.0),
            desired.add(side).normalize(), desired.subtract(side).normalize(),
            desired.multiply(-1.0));
        for (Vec3d candidate : candidates) {
            if (candidate.lengthSquared() < 1.0E-5) continue;
            Vec3d dir = candidate.normalize();
            if (hasSafeStep(bot, dir, 0.75) && hasSafeStep(bot, dir, 1.35)) return dir;
        }
        return null;
    }

    private static boolean hasSafeStep(ServerPlayerEntity bot, Vec3d direction, double distance) {
        var world = bot.getEntityWorld();
        double x = bot.getX() + direction.x * distance;
        double z = bot.getZ() + direction.z * distance;
        int y = MathHelper.floor(bot.getY());
        BlockPos feet = null;
        // Check the expected level and one block up/down for stairs and slabs.
        for (int offset : new int[] {0, -1, 1, -2}) {
            BlockPos candidateFeet = BlockPos.ofFloored(x, y + offset, z);
            BlockPos floor = candidateFeet.down();
            if (world.getBlockState(floor).getCollisionShape(world, floor).isEmpty()) continue;
            if (!world.getBlockState(candidateFeet).getCollisionShape(world, candidateFeet).isEmpty()
                || !world.getBlockState(candidateFeet.up()).getCollisionShape(world, candidateFeet.up()).isEmpty()) continue;
            feet = candidateFeet;
            break;
        }
        if (feet == null) return false;
        if (!world.getBlockState(feet).getCollisionShape(world, feet).isEmpty()
            || !world.getBlockState(feet.up()).getCollisionShape(world, feet.up()).isEmpty()) return false;
        return world.getFluidState(feet).isEmpty() && world.getFluidState(feet.up()).isEmpty();
    }

    private static Vec3d entityPos(Entity entity) {
        return new Vec3d(entity.getX(), entity.getY(), entity.getZ());
    }

    private static void face(ServerPlayerEntity bot, Vec3d target) {
        Vec3d from = bot.getEyePos();
        double dx = target.x - from.x, dy = target.y - from.y, dz = target.z - from.z;
        float yaw = (float) (Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) (-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * 180.0 / Math.PI);
        bot.setYaw(MathHelper.wrapDegrees(yaw));
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
    }

    private static double horizontalDistance(double x1, double z1, double x2, double z2) {
        double dx = x1 - x2, dz = z1 - z2;
        return Math.sqrt(dx * dx + dz * dz);
    }
}
