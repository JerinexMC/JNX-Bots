package com.jerinex.bot.bot;

import com.jerinex.bot.config.CobwebConfig;
import com.jerinex.bot.bot.BotPlacedBlockTracker;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Server-side cobweb placement brain. All placement is support-checked,
 * range-limited, target-specific, and delayed by one tick after selecting the web.
 */
public final class CobwebController {
    private static final Random RANDOM = new Random();
    private static final Logger LOGGER = Logger.getLogger(CobwebController.class.getName());
    private static final Map<String, Brain> BRAINS = new HashMap<>();
    private static final Map<UUID, NearbyCobwebCount> NEARBY_COBWEB_COUNTS = new HashMap<>();
    private record NearbyCobwebCount(BlockPos center, long checkedTick, int count) {}

    private static final class Brain {
        UUID target;
        long lastTargetEatTick = -1000;
        long lastStunWebTick = -1000;
        long lastPredictTick = -1000;
        long lastBubbleTick = -1000;
        long lastHitWebTick = -1000;
        float lastTargetHealth;
        boolean targetWasBlocking;
        boolean targetWasEating;
        long targetFinishedEatingTick = -1;
        int targetShieldDropTicks = -1;
        Pending pending;
        int waterReactionTicks = -1;
        BlockPos waterPos;
        int waterReturnTicks;
        long waterPlacedTick = -1;
        int waterSlot = -1;
        int waterPreviousSlot = -1;
        boolean waterWasWebbed;
        boolean waterQuickAttemptDone;
        float waterPreviousPitch;
        int waterSourceSlot = -1;
        boolean waterWasSwapped;
        long nextPeriodicWaterCheckTick = -1;
        long pressurePlateReadyTick = -1;
        UUID pressurePlateTarget;
        int successfulHitsSinceHitweb;
        int nextHitWebAt = nextHitWebThreshold();
        int hitsWhileWebbed;
        int waterHitThreshold = 3 + RANDOM.nextInt(3);
        BlockPos miningPos;
        long miningStartedTick = -1;
        int miningSequence;
        float miningPreviousYaw;
        float miningPreviousPitch;
        int miningPreviousSlot = -1;
        int miningSwordSourceSlot = -1;
        boolean miningWasHeadWebbed;
        boolean helmetWasEquipped;
        boolean helmetTrackingStarted;
        boolean helmetBroken;
        long lastWebBubbleTick = -1000;
        boolean webBubbleActive;
        boolean webBubbleFinalFeetPending;
        boolean webBubbleWaterPending;
        BlockPos webBubbleInterferencePos;
        long webBubbleInterferenceTick = -1L;
        boolean webBubbleInterferenceWaterPlaced;
        int webBubbleFoodUsesRemaining;
        boolean webBubbleFoodActive;
        boolean webBubbleFailedFoodFallback;
        long webBubbleFailureCooldownUntil = -1L;
        int webBubblePreviousSlot = -1;
        int webBubbleSourceSlot = -1;
        boolean webBubbleWasSwapped;
        boolean lowHealthSurvivalActive;
        boolean lowHealthHeadWebPlaced;
        long lowHealthFoodStartTick = -1;
        boolean lowHealthEscapeReady;
        boolean lowHealthWebKnockbackBubblePending;
        long lowHealthWebKnockbackAtMs;
        boolean lowHealthFoodActive;
        boolean lowHealthFoodAdopted;
        int lowHealthFoodUsesRemaining;
        boolean lowHealthFoodSequenceInitialized;
        int lowHealthFoodPreviousSlot = -1;
        int lowHealthFoodSourceSlot = -1;
        boolean lowHealthFoodWasSwapped;
        UUID webBubbleGambleTarget;
        boolean webBubbleOpponentAteDuringGamble;
    }

    private record Pending(BlockPos pos, int hotbarSlot, int previousSlot, long placeAtTick) {}

    private CobwebController() {}

    /** Track hits received while this individual bot is trapped in a cobweb. */
    public static void recordDamage(ServerPlayerEntity bot) {
        if (bot == null || !bot.isAlive()) return;
        String key = bot.getUuidAsString();
        Brain brain = BRAINS.computeIfAbsent(key, ignored -> new Brain());
        boolean webbed = findPhysicalCobweb(bot) != null;
        if (!webbed) return;
        brain.hitsWhileWebbed++;
        if (bot.getHealth() <= 8.0f) {
            brain.lowHealthWebKnockbackBubblePending = true;
            brain.lowHealthWebKnockbackAtMs = System.currentTimeMillis();
            brain.waterReactionTicks = 6;
        } else if (brain.hitsWhileWebbed >= brain.waterHitThreshold) {
            brain.waterReactionTicks = 6;
        }
    }

    /** @return true only while the bot is committing its one-tick cobweb hotbar/place action. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, String difficulty, long tick) {
        if (bot == null || target == null || !bot.isAlive() || !target.isAlive() || bot.isTeammate(target)) return false;
        String key = bot.getUuidAsString();
        Brain brain = BRAINS.computeIfAbsent(key, ignored -> new Brain());
        if (!target.getUuid().equals(brain.target)) {
            brain.target = target.getUuid();
            brain.lastTargetHealth = target.getHealth();
            brain.targetWasBlocking = target.isBlocking();
            brain.targetShieldDropTicks = -1;
            brain.pending = null;
            brain.successfulHitsSinceHitweb = 0;
            brain.nextHitWebAt = nextHitWebThreshold();
        }

        PlayerInventory inventory = bot.getInventory();
        if (brain.pending != null) {
            Pending pending = brain.pending;
            if (!bot.canSee(target) || !isTargetInFront(bot, target)) {
                inventory.setSelectedSlot(pending.previousSlot());
                brain.pending = null;
                return false;
            }
            if (tick < pending.placeAtTick()) {
                inventory.setSelectedSlot(pending.hotbarSlot());
                return true;
            }
            inventory.setSelectedSlot(pending.hotbarSlot());
            World world = bot.getEntityWorld();
            if (isSafePlacement(world, pending.pos())
                && world.setBlockState(pending.pos(), Blocks.COBWEB.getDefaultState())) {
                BotPlacedBlockTracker.record(world, pending.pos());
                ItemStack web = inventory.getStack(pending.hotbarSlot());
                if (!web.isEmpty() && Registries.ITEM.getId(web.getItem()).getPath().equals("cobweb")) {
                    web.decrement(1);
                    inventory.markDirty();
                }
                world.playSound(null, pending.pos(), SoundEvents.BLOCK_COBWEB_PLACE, SoundCategory.BLOCKS, 0.9f, 0.92f + RANDOM.nextFloat() * 0.16f);
            }
            inventory.setSelectedSlot(pending.previousSlot());
            brain.pending = null;
            return true;
        }

        if (findCobwebTouchingHead(bot) != null) return false;
        double distance = Math.sqrt(bot.squaredDistanceTo(target));
        if (distance > 3.5) return false;

        CobwebConfig.Profile profile = CobwebConfig.forDifficulty(difficulty);
        // Sword-kit utility pressure is only allowed once the opponent's shield is
        // genuinely unavailable: broken/absent, or currently disabled by cooldown.
        if (isSwordKit(bot) && hasUsableOpponentShield(target)) return false;
        // Never queue an offensive web or pressure-plate response through walls or behind the bot.
        if (!bot.canSee(target) || !isTargetInFront(bot, target)) return false;
        if (profile.pressurePlateWebbing && handlePressurePlateWebbing(bot, target, tick, brain)) return true;
        int webCount = countCobwebs(bot);
        boolean reducedWebReserve = (difficulty.equals("medium") || difficulty.equals("hard")) && webCount <= 20;
        BlockPos targetFeet = target.getBlockPos();
        boolean targetEating = target.isUsingItem() && isFood(target.getActiveItem());
        if (targetEating) brain.lastTargetEatTick = tick;
        if (brain.targetWasEating && !targetEating) brain.targetFinishedEatingTick = tick;
        brain.targetWasEating = targetEating;

        // Queue a feet web shortly after the opponent finishes eating, then resume normal combat.
        if (!targetEating && brain.targetFinishedEatingTick >= 0
            && tick - brain.targetFinishedEatingTick <= 8
            && tryQueue(bot, target, targetFeet, tick, brain, false)) {
            brain.targetFinishedEatingTick = -1;
            brain.lastTargetEatTick = -1000;
            return true;
        }
        if (brain.targetFinishedEatingTick >= 0 && tick - brain.targetFinishedEatingTick > 8) {
            brain.targetFinishedEatingTick = -1;
        }

        boolean targetBlocking = target.isBlocking();
        if (brain.targetWasBlocking && !targetBlocking) brain.targetShieldDropTicks = 0;
        else if (brain.targetShieldDropTicks >= 0) brain.targetShieldDropTicks++;
        brain.targetWasBlocking = targetBlocking;

        BlockPos behind = behindTarget(target);
        BlockPos head = targetFeet.up();

        // Hitweb is paced by successful hits: choose 6, 8, or 10 each cycle.
        // If the configured chance fails, skip this cycle rather than retrying every tick.
        boolean targetInCobweb = worldBlockIsCobweb(target, target.getBlockPos())
            || worldBlockIsCobweb(target, target.getBlockPos().up());
        // Three or more nearby opponents means the bot should prioritize predictive
        // cobweb placement and combat positioning, not hitweb/stunweb commitments.
        boolean crowdedTeamFight = countNearbyPlayers(bot, 4.0) >= 2;
        if (!crowdedTeamFight && profile.hitweb && countNearbyPlayers(bot, 5.0) >= 2 && !targetInCobweb
            && tick - brain.lastHitWebTick >= 12 && RANDOM.nextFloat() < 0.75f
            && tryQueue(bot, target, behind, tick, brain, true)) {
            brain.successfulHitsSinceHitweb = 0;
            brain.nextHitWebAt = nextHitWebThreshold();
            brain.lastHitWebTick = tick;
            return true;
        }
        if (!crowdedTeamFight && profile.hitweb && !targetInCobweb && brain.successfulHitsSinceHitweb >= brain.nextHitWebAt
            && tick - brain.lastHitWebTick >= 12) {
            if (!chance(profile.hitwebChance)) {
                brain.successfulHitsSinceHitweb = 0;
                brain.nextHitWebAt = nextHitWebThreshold();
            } else if (tryQueue(bot, target, behind, tick, brain, true)) {
                brain.successfulHitsSinceHitweb = 0;
                brain.nextHitWebAt = nextHitWebThreshold();
                brain.lastHitWebTick = tick;
                return true;
            }
        }

        // Stunweb follows a shield break and a follow-up hit, with a random 2-6 tick wait.
        if (!crowdedTeamFight && profile.stunWeb && brain.targetShieldDropTicks >= 0
            && brain.targetShieldDropTicks <= 16 && target.getHealth() < brain.lastTargetHealth
            && tick - brain.lastStunWebTick >= 30
            && tryQueue(bot, target, targetFeet, tick, brain, true)) {
            brain.lastStunWebTick = tick;
            brain.targetShieldDropTicks = -1;
            return true;
        }

        // A crawling opponent occupies the low crawl space. Do not replace the
        // overhead clearance block that mine-chase just removed with a cobweb.
        if (!isCrawling(target) && profile.headweb && hasNearbySupport(bot.getEntityWorld(), head)
            && target.getVelocity().horizontalLengthSquared() > 0.015
            && RANDOM.nextFloat() < (difficulty.equals("hard") ? 0.22f : difficulty.equals("medium") ? 0.096f : 0.12f)
            && tryQueue(bot, target, head, tick, brain, false)) return true;

        // Web bubble: a rare emergency escape when the bot is near defeat.
        if (!reducedWebReserve && profile.webBubble && tick - brain.lastBubbleTick >= 100
            && bot.getHealth() <= 4.0f && target.getHealth() >= bot.getHealth() + 4.0f
            && RANDOM.nextFloat() < (difficulty.equals("medium") ? 0.20f : 0.25f) && tryQueue(bot, target, bot.getBlockPos(), tick, brain, false)) {
            brain.lastBubbleTick = tick;
            return true;
        }

        // Counterweb: if the bot is webbed, occasionally answer a nearby webbed target.
        if (!reducedWebReserve && profile.counterweb && bot.getEntityWorld().getBlockState(bot.getBlockPos()).isOf(Blocks.COBWEB)
            && bot.getEntityWorld().getBlockState(targetFeet).isOf(Blocks.COBWEB)
            && RANDOM.nextFloat() < (difficulty.equals("medium") ? 0.16f : 0.20f) && tryQueue(bot, target, behind, tick, brain, false)) return true;

        brain.lastTargetHealth = target.getHealth();
        return false;
    }

    private static boolean isCrawling(LivingEntity target) {
        return target != null && target.getPose() == net.minecraft.entity.EntityPose.SWIMMING;
    }

    private static boolean tryQueue(ServerPlayerEntity bot, LivingEntity target, BlockPos pos, long tick, Brain brain, boolean allowCloseRange) {
        double targetDistance = Math.sqrt(bot.squaredDistanceTo(target));
        if (targetDistance > 3.5 || (!allowCloseRange && targetDistance < 2.4)) return false;
        // Also reject already queued/direct requests aimed into a crawler's head
        // clearance, regardless of which offensive web tactic requested them.
        if (isCrawling(target) && pos.equals(target.getBlockPos().up())) return false;
        World world = bot.getEntityWorld();
        BlockPos supportedPos = findSupportedPlacement(world, pos);
        if (supportedPos == null) return false;
        int webSlot = findCobweb(bot);
        if (webSlot < 0) return false;
        PlayerInventory inventory = bot.getInventory();
        int previous = inventory.getSelectedSlot();
        if (webSlot >= 9) {
            inventory.swapSlotWithHotbar(webSlot);
            webSlot = previous;
        }
        inventory.setSelectedSlot(webSlot);
        aimAt(bot, pos);
        brain.pending = new Pending(supportedPos.toImmutable(), webSlot, previous, tick + 1);
        return true;
    }

    /**
     * Owns all actions while a bot is trapped at critical health and losing the health race.
     * This runs before every ordinary cobweb/water/utility controller.
     */
    public static boolean tickLowHealthCobwebSurvival(ServerPlayerEntity bot, LivingEntity target,
                                                       String difficulty, long tick) {
        if (bot == null || !bot.isAlive()) return false;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuidAsString(), ignored -> new Brain());
        boolean physicallyWebbed = findPhysicalCobweb(bot) != null;
        boolean inDanger = physicallyWebbed
            && (bot.getHealth() <= 8.0f || brain.lowHealthSurvivalActive)
            && target != null && target.isAlive() && target.getHealth() > bot.getHealth();

        if (!inDanger) {
            if (brain.lowHealthSurvivalActive) {
                if (brain.lowHealthFoodActive && bot.isUsingItem() && isFood(bot.getActiveItem())) {
                    bot.stopUsingItem();
                }
                restoreLowHealthFoodSlot(bot, brain);
                brain.lowHealthSurvivalActive = false;
                brain.lowHealthHeadWebPlaced = false;
                brain.lowHealthFoodStartTick = -1;
                brain.lowHealthFoodActive = false;
                brain.lowHealthFoodAdopted = false;
                brain.lowHealthFoodUsesRemaining = 0;
                brain.lowHealthFoodSequenceInitialized = false;
            }
            return false;
        }

        if (brain.lowHealthEscapeReady) return false;

        brain.lowHealthSurvivalActive = true;
        if (!brain.lowHealthFoodSequenceInitialized) {
            brain.lowHealthFoodUsesRemaining = 1 + RANDOM.nextInt(2);
            brain.lowHealthFoodSequenceInitialized = true;
        }
        // Suppress both the fast response and the recurring 60-tick water detector.
        // This flag is refreshed every tick while the emergency owns the bot.
        brain.waterReactionTicks = -1;
        brain.waterWasWebbed = true;
        brain.waterQuickAttemptDone = true;
        brain.nextPeriodicWaterCheckTick = tick + 60;
        brain.webBubbleWaterPending = false;

        if (bot.isUsingItem()) {
            if (isFood(bot.getActiveItem())) {
                // Count a meal already in progress as this emergency's food use;
                // do not start a second eating/inventory routine after it finishes.
                if (!brain.lowHealthFoodActive && !brain.lowHealthFoodAdopted) {
                    brain.lowHealthFoodAdopted = true;
                    brain.lowHealthFoodUsesRemaining = 0;
                    // If a normal food action was already underway when the emergency
                    // began, add the head web immediately rather than placing it after
                    // that meal has already finished.
                    BlockPos headPos = bot.getBlockPos().up();
                    World world = bot.getEntityWorld();
                    if (!world.getBlockState(headPos).isOf(Blocks.COBWEB) && countCobwebs(bot) > 0) {
                        // If the requested head cell is unsupported, resolve down at the
                        // same X/Z to the first genuinely supported placement level.
                        placeSupportedCobweb(bot, headPos);
                    }
                    brain.lowHealthHeadWebPlaced = true;
                    brain.lowHealthFoodStartTick = tick;
                }
                return true;
            }
            bot.clearActiveItem();
        }

        if (brain.lowHealthFoodAdopted) {
            brain.lowHealthFoodAdopted = false;
            return true;
        }
        if (brain.lowHealthFoodActive) {
            brain.lowHealthFoodActive = false;
            restoreLowHealthFoodSlot(bot, brain);
            brain.lowHealthFoodUsesRemaining--;
        }

        // Put the second web directly in the block occupied by the bot's head.
        // The feet web is already present, so this is a connected head-and-feet trap,
        // not a floating web beside or above the bot. Wait one full tick before eating.
        if (!brain.lowHealthHeadWebPlaced) {
            BlockPos headPos = bot.getBlockPos().up();
            World world = bot.getEntityWorld();
            if (world.getBlockState(headPos).isOf(Blocks.COBWEB)) {
                brain.lowHealthHeadWebPlaced = true;
            } else if (countCobwebs(bot) > 0) {
                // Never create a head web in unsupported air. If no supported
                // position exists, skip the optional web and continue healing.
                placeSupportedCobweb(bot, headPos);
                brain.lowHealthHeadWebPlaced = true;
            } else if (countCobwebs(bot) <= 0) {
                // Do not prevent a critical-health bot from eating if its kit has no spare web.
                brain.lowHealthHeadWebPlaced = true;
            } else {
                return true;
            }
            brain.lowHealthFoodStartTick = tick + 1;
            return true;
        }
        if (tick < brain.lowHealthFoodStartTick) return true;

        if (brain.lowHealthFoodUsesRemaining > 0 && findFoodSlot(bot) >= 0
            && startLowHealthFood(bot, brain)) {
            return true;
        }

        // Once the 1-2 emergency meals are complete, release ownership and
        // immediately hand the trapped bot to the existing water-escape routine.
        if (brain.lowHealthFoodUsesRemaining <= 0 || findFoodSlot(bot) < 0) {
            brain.lowHealthSurvivalActive = false;
            brain.lowHealthEscapeReady = true;
            brain.waterReactionTicks = 0;
            brain.waterWasWebbed = true;
            brain.waterQuickAttemptDone = true;
            brain.nextPeriodicWaterCheckTick = tick;
            return false;
        }

        return true;
    }

    private static boolean startLowHealthFood(ServerPlayerEntity bot, Brain brain) {
        int foodSlot = findFoodSlot(bot);
        if (foodSlot < 0) return false;
        PlayerInventory inventory = bot.getInventory();
        int previous = inventory.getSelectedSlot();
        int source = foodSlot;
        boolean swapped = foodSlot >= 9;
        if (swapped) {
            inventory.swapSlotWithHotbar(foodSlot);
            foodSlot = previous;
        }
        inventory.setSelectedSlot(foodSlot);
        var result = bot.interactionManager.interactItem(bot, bot.getEntityWorld(),
            inventory.getStack(foodSlot), net.minecraft.util.Hand.MAIN_HAND);
        if (!result.isAccepted()) {
            if (swapped) inventory.swapSlotWithHotbar(source);
            inventory.setSelectedSlot(previous);
            return false;
        }
        brain.lowHealthFoodPreviousSlot = previous;
        brain.lowHealthFoodSourceSlot = source;
        brain.lowHealthFoodWasSwapped = swapped;
        brain.lowHealthFoodActive = true;
        return true;
    }

    private static void restoreLowHealthFoodSlot(ServerPlayerEntity bot, Brain brain) {
        PlayerInventory inventory = bot.getInventory();
        if (brain.lowHealthFoodWasSwapped && brain.lowHealthFoodSourceSlot >= 9
            && brain.lowHealthFoodSourceSlot < inventory.size()) {
            inventory.swapSlotWithHotbar(brain.lowHealthFoodSourceSlot);
        }
        if (brain.lowHealthFoodPreviousSlot >= 0) {
            inventory.setSelectedSlot(brain.lowHealthFoodPreviousSlot);
        }
        brain.lowHealthFoodPreviousSlot = -1;
        brain.lowHealthFoodSourceSlot = -1;
        brain.lowHealthFoodWasSwapped = false;
    }

    /** Run the emergency helmet-break web bubble before ordinary escape or mining. */
    public static boolean tickWebBubble(ServerPlayerEntity bot, LivingEntity target, String difficulty, long tick) {
        if (bot == null || !bot.isAlive()) return false;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuidAsString(), ignored -> new Brain());
        return handleWebBubble(bot, target, difficulty, tick, brain, false);
    }

    /** Emergency bubble used when a disabled/unavailable shield cannot cover an incoming mace slam. */
    public static boolean tickMaceThreatBubble(ServerPlayerEntity bot, String difficulty, long tick) {
        if (bot == null || !bot.isAlive()) return false;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuidAsString(), ignored -> new Brain());
        if (brain.webBubbleWaterPending) {
            BlockPos feet = bot.getBlockPos();
            World world = bot.getEntityWorld();
            if (world.getBlockState(feet).isOf(Blocks.COBWEB)) {
                world.setBlockState(feet, Blocks.AIR.getDefaultState(), 3);
            }
            if (world.getBlockState(feet.up()).isOf(Blocks.COBWEB)) {
                world.setBlockState(feet.up(), Blocks.AIR.getDefaultState(), 3);
            }
            brain.webBubbleWaterPending = false;
            brain.waterReactionTicks = -1;
            brain.waterWasWebbed = false;
            brain.waterQuickAttemptDone = false;
            return true;
        }
        return handleWebBubble(bot, null, difficulty, tick, brain, true);
    }

    /** Run emergency water escape independently of cobweb placement and kit checks. */
    public static boolean tickWateringAway(ServerPlayerEntity bot, String difficulty, long tick,
                                             boolean needsToEat, boolean mediumDurabilityAdvantage) {
        if (bot == null || !bot.isAlive()) return false;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuidAsString(), ignored -> new Brain());
        if (handleWebBubble(bot, null, difficulty, tick, brain, false)) return true;
        // Web escape always precedes healing. If physically trapped, cancel any
        // active meal and bypass the usual reaction delay for an immediate water attempt.
        boolean physicallyWebbed = findPhysicalCobweb(bot) != null;
        if (physicallyWebbed) {
            if (bot.isUsingItem() && isFood(bot.getActiveItem())) bot.stopUsingItem();
            restoreLowHealthFoodSlot(bot, brain);
            brain.lowHealthSurvivalActive = false;
            brain.lowHealthFoodActive = false;
            brain.lowHealthFoodAdopted = false;
            brain.lowHealthFoodSequenceInitialized = false;
            brain.lowHealthFoodUsesRemaining = 0;
            brain.lowHealthFoodStartTick = -1;
            brain.lowHealthEscapeReady = true;
            brain.waterWasWebbed = true;
            brain.waterQuickAttemptDone = true;
            brain.waterReactionTicks = 0;
        } else if (!brain.lowHealthEscapeReady && !brain.webBubbleWaterPending
            && (needsToEat || (bot.isUsingItem() && isFood(bot.getActiveItem())))) {
            return false;
        }
        if (physicallyWebbed && !CobwebConfig.forDifficulty(difficulty).wateringAway) {
            brain.waterReactionTicks = -1;
            return false;
        }
        handleWateringAway(bot, null, difficulty, tick, brain,
            "medium".equals(difficulty) && mediumDurabilityAdvantage);
        if (brain.webBubbleWaterPending && (brain.waterPos != null || brain.waterReactionTicks < 0)) {
            brain.webBubbleWaterPending = false;
        }
        return brain.waterPos != null || brain.webBubbleActive || brain.waterReactionTicks >= 0;
    }

    private static int countNearbyOpponents(ServerPlayerEntity bot, double radius) {
        double radiusSquared = radius * radius;
        return (int) bot.getEntityWorld().getPlayers().stream()
            .filter(player -> player != bot && player.isAlive() && !bot.isTeammate(player))
            .filter(player -> bot.squaredDistanceTo(player) <= radiusSquared)
            .count();
    }

    private static boolean isHeadWebbed(ServerPlayerEntity bot) {
        BlockPos head = BlockPos.ofFloored(bot.getEyePos());
        return bot.getEntityWorld().getBlockState(head).isOf(Blocks.COBWEB)
            || bot.getEntityWorld().getBlockState(head.up()).isOf(Blocks.COBWEB);
    }

    private static void handleWateringAway(ServerPlayerEntity bot, LivingEntity target, String difficulty,
                                             long tick, Brain brain, boolean mediumDurabilityAdvantage) {
        if (!CobwebConfig.forDifficulty(difficulty).wateringAway) return;
        World world = bot.getEntityWorld();
        PlayerInventory inventory = bot.getInventory();

        // Finish an already-running placement before considering another trigger.
        if (brain.waterPos != null) {
            if (tick - brain.waterPlacedTick < Math.max(1, brain.waterReturnTicks)) {
                // Keep moving out of the web while the temporary water source is
                // active. Merely placing water and standing still left bots trapped.
                Vec3d escape = new Vec3d(bot.getX() - (brain.waterPos.getX() + 0.5), 0.0,
                    bot.getZ() - (brain.waterPos.getZ() + 0.5));
                if (escape.lengthSquared() < 1.0E-4) {
                    double yaw = Math.toRadians(bot.getYaw());
                    escape = new Vec3d(Math.sin(yaw), 0.0, -Math.cos(yaw));
                }
                escape = escape.normalize().multiply(0.18);
                bot.setVelocity(escape.x, bot.getVelocity().y, escape.z);
                bot.setSprinting(true);
                if (bot.isOnGround()) bot.jump();
                return;
            }

            boolean sourceStillThere = world.getBlockState(brain.waterPos).isOf(Blocks.WATER);
            if (sourceStillThere) {
                world.setBlockState(brain.waterPos, Blocks.AIR.getDefaultState(), 3);
                world.playSound(null, brain.waterPos, SoundEvents.ITEM_BUCKET_FILL,
                    SoundCategory.BLOCKS, 1.0f, 1.0f);
            }

            // Refund only if this controller collected its own untouched source after four seconds.
            if (sourceStillThere && brain.waterSlot >= 0 && brain.waterSlot < inventory.size()) {
                ItemStack current = inventory.getStack(brain.waterSlot);
                if (current.isEmpty() || current.isOf(Items.BUCKET) || current.isOf(Items.WATER_BUCKET)) {
                    inventory.setStack(brain.waterSlot, Items.WATER_BUCKET.getDefaultStack());
                } else {
                    inventory.insertStack(Items.WATER_BUCKET.getDefaultStack());
                }
            }
            if (brain.waterWasSwapped && brain.waterSourceSlot >= 9
                && brain.waterSourceSlot < inventory.size()) {
                inventory.swapSlotWithHotbar(brain.waterSourceSlot);
            }
            if (brain.waterPreviousSlot >= 0) inventory.setSelectedSlot(brain.waterPreviousSlot);
            bot.setPitch(brain.waterPreviousPitch);

            brain.waterPos = null;
            brain.waterPlacedTick = -1;
            brain.waterSlot = -1;
            brain.waterPreviousSlot = -1;
            brain.waterSourceSlot = -1;
            brain.waterWasSwapped = false;
            brain.waterReactionTicks = -1;
            return;
        }

        // Physical collision-box detection works even with no combat target nearby.
        BlockPos webPos = findPhysicalCobweb(bot);
        // During the low-health sequence, the head web sits directly above the
        // feet web. Use that upper web as the water reference so the source is
        // placed above it instead of trying to place water into the occupied head cell.
        if (brain.lowHealthEscapeReady) {
            BlockPos headPos = BlockPos.ofFloored(bot.getEyePos());
            if (world.getBlockState(headPos).isOf(Blocks.COBWEB)) webPos = headPos;
        }
        boolean webbed = webPos != null;

        if (!webbed) {
            brain.waterWasWebbed = false;
            brain.waterQuickAttemptDone = false;
            brain.waterReactionTicks = -1;
            if (brain.lowHealthEscapeReady) {
                brain.lowHealthEscapeReady = false;
                brain.lowHealthHeadWebPlaced = false;
                brain.lowHealthFoodStartTick = -1;
                brain.lowHealthFoodUsesRemaining = 0;
                brain.lowHealthFoodSequenceInitialized = false;
                brain.lowHealthFoodActive = false;
                brain.lowHealthFoodAdopted = false;
            }
            if (brain.nextPeriodicWaterCheckTick < 0 || tick >= brain.nextPeriodicWaterCheckTick) {
                brain.nextPeriodicWaterCheckTick = tick + 60;
            }
            return;
        }

        // Fast response only on the transition from not-webbed to webbed.
        // One quick attempt is made; if the bot remains trapped, the recurring
        // 60-tick safety check will handle the next attempt.
        if (!brain.waterWasWebbed) {
            brain.waterWasWebbed = true;
            if (!brain.waterQuickAttemptDone) {
                brain.waterQuickAttemptDone = true;
                // In teamfights, delay water placement: one second normally,
                // two seconds when the bot is head-webbed. Outside teamfights
                // retain the existing quick escape response.
                boolean teamfight = countNearbyOpponents(bot, 8.0) >= 2;
                boolean headWebbed = isHeadWebbed(bot);
                brain.waterReactionTicks = teamfight
                    ? (headWebbed ? 41 : 21)
                    : (mediumDurabilityAdvantage ? 21 : 4 + RANDOM.nextInt(6));
            }
        }

        if (brain.nextPeriodicWaterCheckTick < 0) {
            brain.nextPeriodicWaterCheckTick = tick + 60;
        } else if (tick >= brain.nextPeriodicWaterCheckTick) {
            brain.nextPeriodicWaterCheckTick = tick + 60;
            // A periodic check is the fallback for a quick escape that did not
            // fully free the bot. Do not interrupt an in-progress quick reaction.
            if (brain.waterReactionTicks < 0) brain.waterReactionTicks = 0;
        }

        if (brain.waterReactionTicks > 0 && --brain.waterReactionTicks > 0) return;
        if (brain.waterReactionTicks < 0) return;

        int cobwebCount = countNearbyCobwebBlocks(bot, tick);
        int slot = -1;
        for (int i = 0; i < Math.min(36, inventory.size()); i++) {
            if (!inventory.getStack(i).isEmpty() && inventory.getStack(i).isOf(Items.WATER_BUCKET)) {
                slot = i;
                break;
            }
        }
        if (slot < 0) {
            brain.waterReactionTicks = -1;
            return;
        }

        BlockPos waterPlacePos = findWaterAir(world, webPos);
        if (waterPlacePos == null || !world.getBlockState(waterPlacePos).isAir()) {
            brain.waterReactionTicks = -1;
            return;
        }

        int previous = inventory.getSelectedSlot();
        int sourceSlot = slot;
        boolean swapped = slot >= 9;
        if (swapped) {
            inventory.swapSlotWithHotbar(slot);
            slot = previous;
        }
        inventory.setSelectedSlot(slot);

        brain.waterPreviousPitch = bot.getPitch();
        // Straight down: aim at the block immediately beneath the bot.
        bot.setPitch(90.0f);
        bot.setHeadYaw(bot.getYaw());

        // Listener-only update prevents the temporary source from flowing away
        // before the scheduled pickup can remove it.
        if (world.setBlockState(waterPlacePos, Blocks.WATER.getDefaultState(), 2)) {
            BotPlacedBlockTracker.record(world, waterPlacePos);
            world.playSound(null, waterPlacePos, SoundEvents.ITEM_BUCKET_EMPTY,
                SoundCategory.BLOCKS, 1.0f, 1.0f);
            inventory.setStack(slot, Items.BUCKET.getDefaultStack());

            brain.waterPos = waterPlacePos.toImmutable();
            brain.waterPlacedTick = tick;
            // Retrieve promptly: exactly 6 ticks for one nearby cobweb, 10 for two or more.
            brain.waterReturnTicks = cobwebCount == 1 ? 6 : 10;
            brain.waterSlot = slot;
            brain.waterPreviousSlot = previous;
            brain.waterSourceSlot = sourceSlot;
            brain.waterWasSwapped = swapped;
        } else {
            if (swapped) inventory.swapSlotWithHotbar(sourceSlot);
            inventory.setSelectedSlot(previous);
            bot.setPitch(brain.waterPreviousPitch);
            brain.waterReactionTicks = -1;
        }
    }

    /** Cancel only the active defensive mining action, preserving other cobweb state. */
    public static void cancelDefensiveMining(ServerPlayerEntity bot) {
        if (bot == null) return;
        Brain brain = BRAINS.get(bot.getUuidAsString());
        if (brain == null || brain.miningPos == null) return;
        boolean stillWeb = bot.getEntityWorld().getBlockState(brain.miningPos).isOf(Blocks.COBWEB);
        stopDefensiveMining(bot, brain, stillWeb);
    }

    /** Restore all temporary cobweb actions when combat AI is disabled. */
    public static void cancelTemporaryActions(ServerPlayerEntity bot) {
        if (bot == null) return;
        Brain brain = BRAINS.get(bot.getUuidAsString());
        if (brain == null) return;
        cancelDefensiveMining(bot);
        if (brain.lowHealthFoodActive && bot.isUsingItem() && isFood(bot.getActiveItem())) bot.stopUsingItem();
        restoreLowHealthFoodSlot(bot, brain);
        brain.lowHealthSurvivalActive = false;
        brain.lowHealthHeadWebPlaced = false;
        brain.lowHealthFoodActive = false;
        brain.lowHealthFoodAdopted = false;
        brain.lowHealthFoodUsesRemaining = 0;
        brain.lowHealthFoodSequenceInitialized = false;
        if (brain.webBubbleActive || brain.webBubbleFoodActive) {
            if (bot.isUsingItem() && isFood(bot.getActiveItem())) bot.clearActiveItem();
            restoreWebBubbleFoodSlot(bot, brain);
            brain.webBubbleActive = false;
            brain.webBubbleFinalFeetPending = false;
            brain.webBubbleFoodActive = false;
            brain.webBubbleFoodUsesRemaining = 0;
        }
        if (brain.waterPos != null) {
            World world = bot.getEntityWorld();
            PlayerInventory inventory = bot.getInventory();
            if (world.getBlockState(brain.waterPos).isOf(Blocks.WATER)) {
                world.setBlockState(brain.waterPos, Blocks.AIR.getDefaultState(), 3);
                world.playSound(null, brain.waterPos, SoundEvents.ITEM_BUCKET_FILL,
                    SoundCategory.BLOCKS, 1.0f, 1.0f);
            }
            if (brain.waterSlot >= 0 && brain.waterSlot < inventory.size()) {
                ItemStack current = inventory.getStack(brain.waterSlot);
                if (current.isEmpty() || current.isOf(Items.BUCKET) || current.isOf(Items.WATER_BUCKET)) {
                    inventory.setStack(brain.waterSlot, Items.WATER_BUCKET.getDefaultStack());
                } else {
                    inventory.insertStack(Items.WATER_BUCKET.getDefaultStack());
                }
            }
            if (brain.waterWasSwapped && brain.waterSourceSlot >= 9
                && brain.waterSourceSlot < inventory.size()) {
                inventory.swapSlotWithHotbar(brain.waterSourceSlot);
            }
            if (brain.waterPreviousSlot >= 0) inventory.setSelectedSlot(brain.waterPreviousSlot);
            bot.setPitch(brain.waterPreviousPitch);
        }
        brain.waterPos = null;
        brain.waterPlacedTick = -1;
        brain.waterSlot = -1;
        brain.waterPreviousSlot = -1;
        brain.waterSourceSlot = -1;
        brain.waterWasSwapped = false;
        brain.waterReactionTicks = -1;
        brain.waterWasWebbed = false;
        brain.waterQuickAttemptDone = false;
        brain.webBubbleWaterPending = false;
    }

    /** Defensive mining: start a real server-side block-breaking action and always cancel it safely. */
    public static boolean tickDefensiveMining(ServerPlayerEntity bot, long tick, boolean needsToEat) {
        if (bot == null || !bot.isAlive()) return false;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuidAsString(), ignored -> new Brain());
        if (brain.waterPos != null || brain.waterReactionTicks >= 0) {
            if (brain.miningPos != null) {
                boolean stillWeb = bot.getEntityWorld().getBlockState(brain.miningPos).isOf(Blocks.COBWEB);
                stopDefensiveMining(bot, brain, stillWeb);
            }
            return false;
        }
        World world = bot.getEntityWorld();
        BlockPos headCobweb = findCobwebTouchingHead(bot);

        if (brain.miningPos != null) {
            boolean blockStillWeb = world.getBlockState(brain.miningPos).isOf(Blocks.COBWEB);
            boolean headStillWebbed = headCobweb != null;
            // Four hearts or less is an unconditional abort: stop mining now and
            // return control to food/escape logic, even if the hunger heuristic missed it.
            if (needsToEat || bot.getHealth() <= 8.0f || !headStillWebbed || !blockStillWeb
                || tick - brain.miningStartedTick >= 40) {
                stopDefensiveMining(bot, brain, blockStillWeb);
                return false;
            }
            return true;
        }

        // Defensive mining is strictly limited to a cobweb intersecting the bot's head hitbox.
        // Crosshair, feet, legs, and nearby cobwebs must never trigger this behavior.
        // Never begin a mining sequence at four hearts or lower; survival food
        // and escape take priority over clearing a web.
        if (bot.getHealth() <= 8.0f || needsToEat || headCobweb == null) return false;

        brain.miningPreviousYaw = bot.getYaw();
        brain.miningPreviousPitch = bot.getPitch();
        brain.miningPreviousSlot = bot.getInventory().getSelectedSlot();
        brain.miningSwordSourceSlot = equipSwordForCobwebMining(bot);
        brain.miningWasHeadWebbed = true;
        brain.miningPos = headCobweb.toImmutable();
        brain.miningStartedTick = tick;
        aimAt(bot, headCobweb);
        runPlayerCommand(bot, "attack continuous");
        return true;
    }

    /** Universal rule: mine a head-intersecting cobweb with a sword. */
    private static int equipSwordForCobwebMining(ServerPlayerEntity bot) {
        var inventory = bot.getInventory();
        for (int slot = 0; slot < Math.min(36, inventory.size()); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !Registries.ITEM.getId(stack.getItem()).getPath().endsWith("_sword")) continue;
            if (slot >= 9) {
                inventory.swapSlotWithHotbar(slot);
            } else {
                inventory.setSelectedSlot(slot);
            }
            return slot >= 9 ? slot : -1;
        }
        return -1;
    }

    private static void stopDefensiveMining(ServerPlayerEntity bot, Brain brain, boolean blockStillWeb) {
        if (brain.miningPos != null) {
            runPlayerCommand(bot, "stop");
        }
        bot.setYaw(brain.miningPreviousYaw);
        bot.setHeadYaw(brain.miningPreviousYaw);
        bot.setPitch(brain.miningPreviousPitch);
        if (brain.miningSwordSourceSlot >= 9 && brain.miningPreviousSlot >= 0) {
            bot.getInventory().swapSlotWithHotbar(brain.miningSwordSourceSlot);
        }
        if (brain.miningPreviousSlot >= 0) bot.getInventory().setSelectedSlot(brain.miningPreviousSlot);
        brain.miningPreviousSlot = -1;
        brain.miningSwordSourceSlot = -1;
        brain.miningPos = null;
        brain.miningStartedTick = -1;
        brain.miningWasHeadWebbed = false;
    }

    /**
     * Uses the same tested /player command path as the server's fake-player controls.
     * Deliberately never invokes the one-shot "attack" form: mining starts with
     * "attack continuous" and is cancelled with "stop".
     */
    private static void runPlayerCommand(ServerPlayerEntity bot, String action) {
        ServerWorld world = (ServerWorld) bot.getEntityWorld();
        try {
            world.getServer().getCommandManager().getDispatcher().execute(
                "player " + bot.getName().getString() + " " + action,
                world.getServer().getCommandSource()
            );
        } catch (CommandSyntaxException exception) {
            LOGGER.log(Level.WARNING, "Failed to run player command for bot " + bot.getName().getString()
                + ": " + action, exception);
        }
    }

    private static boolean handleWebBubble(ServerPlayerEntity bot, LivingEntity target, String difficulty, long tick, Brain brain, boolean maceThreat) {
        if (brain.webBubbleFailedFoodFallback) return tickFailedBubbleFoodFallback(bot, brain);
        CobwebConfig.Profile profile = CobwebConfig.forDifficulty(difficulty);
        if (brain.webBubbleInterferencePos != null && tick < brain.webBubbleInterferenceTick) return true;
        if (brain.webBubbleInterferencePos != null && tick >= brain.webBubbleInterferenceTick) {
            BlockPos blocked = brain.webBubbleInterferencePos;
            BlockState blockedState = bot.getEntityWorld().getBlockState(blocked);
            if (!brain.webBubbleInterferenceWaterPlaced) {
                if (isLeverOrButton(blockedState)) {
                    bot.getEntityWorld().setBlockState(blocked, Blocks.WATER.getDefaultState(), 3);
                    brain.webBubbleInterferenceWaterPlaced = true;
                    brain.webBubbleInterferenceTick = tick + 1L;
                    return true;
                }
                brain.webBubbleInterferencePos = null;
            } else {
                if (blockedState.isOf(Blocks.WATER)) bot.getEntityWorld().setBlockState(blocked, Blocks.AIR.getDefaultState(), 3);
                brain.webBubbleInterferencePos = null;
                brain.webBubbleInterferenceWaterPlaced = false;
            }
        }
        boolean lowHealthKnockbackBubble = brain.lowHealthWebKnockbackBubblePending
            && bot.getHealth() <= 8.0f
            && System.currentTimeMillis() - brain.lowHealthWebKnockbackAtMs <= 1500L
            && findPhysicalCobweb(bot) == null;
        if (brain.lowHealthWebKnockbackBubblePending && !lowHealthKnockbackBubble) {
            brain.lowHealthWebKnockbackBubblePending = false;
        }
        if (!maceThreat && !lowHealthKnockbackBubble && (!profile.webBubble || !profile.wateringAway)) return false;
        ItemStack helmet = bot.getEquippedStack(EquipmentSlot.HEAD);
        boolean hasHelmet = !helmet.isEmpty();
        if (hasHelmet) {
            brain.helmetWasEquipped = true;
            brain.helmetTrackingStarted = true;
        } else if (!brain.helmetTrackingStarted) {
            brain.helmetTrackingStarted = true;
        } else if (brain.helmetWasEquipped) {
            brain.helmetBroken = true;
        }

        if (brain.webBubbleActive) {
            // Knockback may move the bot after the first pair was placed. Re-check
            // its actual feet/head cells once and add the final feet web if needed.
            if (brain.webBubbleFinalFeetPending) {
                BlockPos currentFeet = bot.getBlockPos();
                placeBubbleWebIfAir(bot, currentFeet);
                placeBubbleWebIfAir(bot, currentFeet.up());
                brain.webBubbleFinalFeetPending = false;
            }
            if (bot.isUsingItem() && isFood(bot.getActiveItem())) {
                brain.webBubbleFoodActive = true;
                moveBackwardAndJump(bot);
                return true;
            }
            if (brain.webBubbleFoodActive) {
                brain.webBubbleFoodActive = false;
                restoreWebBubbleFoodSlot(bot, brain);
                brain.webBubbleFoodUsesRemaining--;
            }
            if (brain.webBubbleFoodUsesRemaining > 0) {
                if (startWebBubbleFood(bot, brain)) {
                    moveBackwardAndJump(bot);
                    return true;
                }
                // A successful bubble always gets its post-bubble meal. Retry
                // a rejected interaction instead of silently skipping the food.
                if (findFoodSlot(bot) >= 0) return true;
                brain.webBubbleFoodUsesRemaining = 0;
            }
            brain.webBubbleActive = false;
            brain.waterWasWebbed = true;
            brain.waterQuickAttemptDone = true;
            brain.waterReactionTicks = 0;
            brain.webBubbleWaterPending = true;
            brain.nextPeriodicWaterCheckTick = tick;
            return true;
        }

        if ((!maceThreat && !lowHealthKnockbackBubble && (!brain.helmetBroken || hasHelmet || bot.getHealth() > 10.0f
                || countNearbyPlayers(bot, 5.0) < 2))
            || brain.webBubbleWaterPending || brain.waterPos != null || bot.isUsingItem()
            || tick - brain.lastWebBubbleTick < 40 || tick < brain.webBubbleFailureCooldownUntil
            || (maceThreat && bot.getHealth() > 12.0f)
            || findPhysicalCobweb(bot) != null || findItem(bot, Items.COBWEB, 2) < 0
            || findFoodSlot(bot) < 0 || (!maceThreat && findItem(bot, Items.WATER_BUCKET, 1) < 0)) return false;

        BlockPos feet = bot.getBlockPos();
        BlockPos head = feet.up();
        World world = bot.getEntityWorld();
        BlockPos supportedFeet = findSupportedPlacement(world, feet);
        BlockPos supportedHead = findSupportedPlacement(world, head);
        // The two-cell bubble must remain a connected feet/head pair. A head
        // cell supported only by the feet cobweb is not real block support.
        if (supportedFeet == null || supportedHead == null || !supportedHead.equals(supportedFeet.up())) {
            brain.webBubbleFailedFoodFallback = true;
            brain.webBubbleFailureCooldownUntil = tick + 200L;
            return tickFailedBubbleFoodFallback(bot, brain);
        }
        if (!world.setBlockState(supportedFeet, Blocks.COBWEB.getDefaultState(), 3)) {
            brain.webBubbleFailedFoodFallback = true;
            brain.webBubbleFailureCooldownUntil = tick + 200L;
            return tickFailedBubbleFoodFallback(bot, brain);
        }
        BotPlacedBlockTracker.record(world, supportedFeet);
        if (!world.setBlockState(supportedHead, Blocks.COBWEB.getDefaultState(), 3)) {
            world.setBlockState(supportedFeet, Blocks.AIR.getDefaultState(), 3);
            brain.webBubbleFailedFoodFallback = true;
            brain.webBubbleFailureCooldownUntil = tick + 200L;
            return tickFailedBubbleFoodFallback(bot, brain);
        }
        BotPlacedBlockTracker.record(world, supportedHead);
        consumeItems(bot, Items.COBWEB, 2);
        world.playSound(null, supportedFeet, SoundEvents.BLOCK_COBWEB_PLACE, SoundCategory.BLOCKS, 1.0f, 1.0f);
        world.playSound(null, supportedHead, SoundEvents.BLOCK_COBWEB_PLACE, SoundCategory.BLOCKS, 1.0f, 1.0f);
        brain.webBubbleActive = true;
        brain.webBubbleFinalFeetPending = true;
        brain.lowHealthWebKnockbackBubblePending = false;
        brain.webBubbleFoodUsesRemaining = 1;
        brain.webBubbleFoodActive = false;
        brain.lastWebBubbleTick = tick;
        return true;
    }

    private static boolean placeBubbleWebIfAir(ServerPlayerEntity bot, BlockPos requestedPos) {
        BlockPos pos = findSupportedPlacement(bot.getEntityWorld(), requestedPos);
        if (pos == null) return false;
        int slot = findItem(bot, Items.COBWEB, 1);
        if (slot < 0 || !bot.getEntityWorld().setBlockState(pos, Blocks.COBWEB.getDefaultState(), 3)) return false;
        bot.getInventory().getStack(slot).decrement(1);
        bot.getInventory().markDirty();
        BotPlacedBlockTracker.record(bot.getEntityWorld(), pos);
        bot.getEntityWorld().playSound(null, pos, SoundEvents.BLOCK_COBWEB_PLACE,
            SoundCategory.BLOCKS, 1.0f, 1.0f);
        return true;
    }

    /** If a bubble placement fails, stop retrying it and spend the time eating instead. */
    private static boolean tickFailedBubbleFoodFallback(ServerPlayerEntity bot, Brain brain) {
        if (bot.isUsingItem() && isFood(bot.getActiveItem())) {
            brain.webBubbleFoodActive = true;
            return true;
        }
        if (brain.webBubbleFoodActive) {
            brain.webBubbleFoodActive = false;
            restoreWebBubbleFoodSlot(bot, brain);
            brain.webBubbleFailedFoodFallback = false;
            return false;
        }
        if (findFoodSlot(bot) < 0) {
            brain.webBubbleFailedFoodFallback = false;
            return false;
        }
        if (startWebBubbleFood(bot, brain)) {
            brain.webBubbleFoodActive = true;
            return true;
        }
        // Keep the fallback latched while food is available; never return to
        // repeatedly attempting the bubble after a rejected food interaction.
        return true;
    }

    private static boolean startWebBubbleFood(ServerPlayerEntity bot, Brain brain) {
        int foodSlot = findFoodSlot(bot);
        if (foodSlot < 0) return false;
        var inventory = bot.getInventory();
        int previous = inventory.getSelectedSlot();
        int source = foodSlot;
        boolean swapped = foodSlot >= 9;
        if (swapped) {
            inventory.swapSlotWithHotbar(foodSlot);
            foodSlot = previous;
        }
        inventory.setSelectedSlot(foodSlot);
        var result = bot.interactionManager.interactItem(bot, bot.getEntityWorld(),
            inventory.getStack(foodSlot), net.minecraft.util.Hand.MAIN_HAND);
        if (!result.isAccepted()) {
            if (swapped) inventory.swapSlotWithHotbar(source);
            inventory.setSelectedSlot(previous);
            return false;
        }
        brain.webBubblePreviousSlot = previous;
        brain.webBubbleSourceSlot = source;
        brain.webBubbleWasSwapped = swapped;
        brain.webBubbleFoodActive = true;
        return true;
    }

    private static void restoreWebBubbleFoodSlot(ServerPlayerEntity bot, Brain brain) {
        if (brain.webBubbleWasSwapped && brain.webBubbleSourceSlot >= 9
            && brain.webBubbleSourceSlot < bot.getInventory().size()) {
            bot.getInventory().swapSlotWithHotbar(brain.webBubbleSourceSlot);
        }
        if (brain.webBubblePreviousSlot >= 0) bot.getInventory().setSelectedSlot(brain.webBubblePreviousSlot);
        brain.webBubblePreviousSlot = -1;
        brain.webBubbleSourceSlot = -1;
        brain.webBubbleWasSwapped = false;
    }

    private static int findFoodSlot(ServerPlayerEntity bot) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (!stack.isEmpty() && isFood(stack)) return i;
        }
        return -1;
    }

    private static int findItem(PlayerEntity bot, net.minecraft.item.Item item, int needed) {
        int count = 0;
        int first = -1;
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (!stack.isOf(item)) continue;
            if (first < 0) first = i;
            count += stack.getCount();
        }
        return count >= needed ? first : -1;
    }

    private static void consumeItems(ServerPlayerEntity bot, net.minecraft.item.Item item, int amount) {
        for (int i = 0; i < bot.getInventory().size() && amount > 0; i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (!stack.isOf(item)) continue;
            int used = Math.min(amount, stack.getCount());
            stack.decrement(used);
            amount -= used;
        }
        bot.getInventory().markDirty();
    }

    private static void moveBackwardAndJump(ServerPlayerEntity bot) {
        PlayerEntity opponent = bot.getEntityWorld().getPlayers().stream()
            .filter(player -> player != bot && player.isAlive() && !bot.isTeammate(player))
            .min(java.util.Comparator.comparingDouble(player -> bot.squaredDistanceTo(player))).orElse(null);
        Vec3d away = opponent == null
            ? bot.getRotationVec(1.0f).multiply(-1.0)
            : new Vec3d(bot.getX() - opponent.getX(), 0.0, bot.getZ() - opponent.getZ());
        if (away.lengthSquared() > 0.0001) away = away.normalize().multiply(0.18);
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        bot.setVelocity(away.x, bot.getVelocity().y, away.z);
        if (bot.isOnGround()) bot.jump();
    }

    private static BlockPos findPhysicalCobweb(ServerPlayerEntity bot) {
        var box = bot.getBoundingBox();
        World world = bot.getEntityWorld();
        int minX = MathHelper.floor(box.minX);
        int minY = MathHelper.floor(box.minY);
        int minZ = MathHelper.floor(box.minZ);
        int maxX = MathHelper.floor(box.maxX - 1.0E-7);
        int maxY = MathHelper.floor(box.maxY - 1.0E-7);
        int maxZ = MathHelper.floor(box.maxZ - 1.0E-7);
        BlockPos closest = null;
        double closestDistance = Double.MAX_VALUE;
        Vec3d center = new Vec3d(bot.getX(), bot.getY(), bot.getZ());
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!world.getBlockState(pos).isOf(Blocks.COBWEB)) continue;
                    double distance = center.squaredDistanceTo(Vec3d.ofCenter(pos));
                    if (distance < closestDistance) {
                        closestDistance = distance;
                        closest = pos.toImmutable();
                    }
                }
            }
        }
        return closest;
    }

    private static int countNearbyPlayers(ServerPlayerEntity bot, double radius) {
        double radiusSquared = radius * radius;
        return (int) bot.getEntityWorld().getPlayers().stream()
            .filter(player -> player != bot && player.isAlive()
                && bot.squaredDistanceTo(player) <= radiusSquared)
            .count();
    }

    private static BlockPos findWaterAir(World world, BlockPos webPos) {
        // Water must be placed directly above the cobweb, never inside it or beside it.
        BlockPos above = webPos.up();
        return world.getBlockState(above).isAir() ? above : null;
    }

    private static int countNearbyCobwebBlocks(ServerPlayerEntity bot, long tick) {
        BlockPos center = bot.getBlockPos();
        NearbyCobwebCount cached = NEARBY_COBWEB_COUNTS.get(bot.getUuid());
        if (cached != null && cached.center().equals(center) && tick - cached.checkedTick() < 3L) {
            return cached.count();
        }
        int count = 0;
        World world = bot.getEntityWorld();
        for (int x = -2; x <= 2; x++) for (int y = -2; y <= 2; y++) for (int z = -2; z <= 2; z++) {
            if (x * x + y * y + z * z > 4) continue;
            if (world.getBlockState(center.add(x, y, z)).isOf(Blocks.COBWEB)) count++;
        }
        NEARBY_COBWEB_COUNTS.put(bot.getUuid(), new NearbyCobwebCount(center.toImmutable(), tick, count));
        return count;
    }

    /** Runs before normal combat gating so a webbed target can be plated even when line of sight is blocked. */
    public static boolean tickPressurePlateWebbing(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || target == null || !bot.isAlive() || !target.isAlive() || bot.isTeammate(target)) return false;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuidAsString(), ignored -> new Brain());

        // Defensive self-web mining temporarily swaps a sword into the selected hotbar
        // slot. Do not run the offensive pressure-plate inventory swap at the same time:
        // the two temporary swaps can overlap and leave the sword in the wrong slot.
        // Finish clearing the bot's own head web first, then resume trapping the target.
        if (brain.miningPos != null || findCobwebTouchingHead(bot) != null) return false;

        return handlePressurePlateWebbing(bot, target, tick, brain);
    }

    private static boolean handlePressurePlateWebbing(ServerPlayerEntity bot, LivingEntity target, long tick, Brain brain) {
        if (!(target instanceof PlayerEntity)) return false;
        PlayerInventory inventory = bot.getInventory();
        World world = target.getEntityWorld();
        BlockPos feet = target.getBlockPos();
        double distanceSquared = bot.squaredDistanceTo(target);
        boolean headWebbed = world.getBlockState(feet.up()).isOf(Blocks.COBWEB)
            || world.getBlockState(BlockPos.ofFloored(target.getEyePos())).isOf(Blocks.COBWEB);
        if (!headWebbed || distanceSquared > 9.0) {
            brain.pressurePlateReadyTick = -1;
            brain.pressurePlateTarget = null;
            return false;
        }

        // Start a full 20-tick reaction window for each newly webbed target.
        // This is time-based rather than a decrementing counter because this
        // handler can be reached from more than one controller path in a tick.
        if (!target.getUuid().equals(brain.pressurePlateTarget)) {
            brain.pressurePlateTarget = target.getUuid();
            brain.pressurePlateReadyTick = tick + 20L;
            return false;
        }
        if (brain.pressurePlateReadyTick < 0) {
            brain.pressurePlateReadyTick = tick + 20L;
            return false;
        }
        if (tick < brain.pressurePlateReadyTick) return false;

        // Do not repeatedly replace an already placed plate.
        if (Registries.BLOCK.getId(world.getBlockState(feet).getBlock()).getPath().endsWith("pressure_plate")) {
            brain.pressurePlateReadyTick = -1;
            brain.pressurePlateTarget = null;
            return false;
        }
        aimAt(bot, feet);

        int slot = -1;
        String itemId = null;
        for (int i = 0; i < Math.min(36, inventory.size()); i++) {
            ItemStack stack = inventory.getStack(i);
            if (stack.isEmpty()) continue;
            String id = Registries.ITEM.getId(stack.getItem()).getPath();
            if (id.endsWith("pressure_plate")) {
                slot = i;
                itemId = id;
                break;
            }
        }
        if (slot < 0) {
            int logSlot = findItem(bot, Items.OAK_LOG, 1);
            if (logSlot >= 0) {
                ItemStack logs = inventory.getStack(logSlot);
                if (logs.getCount() == 1) {
                    inventory.setStack(logSlot, new ItemStack(Items.OAK_PRESSURE_PLATE, 2));
                } else {
                    logs.decrement(1);
                    ItemStack plates = new ItemStack(Items.OAK_PRESSURE_PLATE, 2);
                    if (!inventory.insertStack(plates)) logs.increment(1);
                }
                for (int i = 0; i < Math.min(36, inventory.size()); i++) {
                    ItemStack stack = inventory.getStack(i);
                    if (!stack.isEmpty() && stack.isOf(Items.OAK_PRESSURE_PLATE)) {
                        slot = i;
                        itemId = "oak_pressure_plate";
                        break;
                    }
                }
            }
        }
        if (slot < 0 || itemId == null) {
            brain.pressurePlateReadyTick = tick + 20L;
            return false;
        }

        BlockState existing = world.getBlockState(feet);
        if (existing.isOf(Blocks.COBWEB)) {
            world.setBlockState(feet, Blocks.AIR.getDefaultState(), 3);
            world.playSound(null, feet, SoundEvents.BLOCK_COBWEB_BREAK,
                SoundCategory.BLOCKS, 1.0f, 1.0f);
            existing = world.getBlockState(feet);
        }
        if (!existing.isAir()) {
            brain.pressurePlateReadyTick = tick + 20L;
            return false;
        }
        var plate = Registries.BLOCK.get(Identifier.of("minecraft", itemId));
        BlockState plateState = plate.getDefaultState();
        if (plate == Blocks.AIR || !plateState.canPlaceAt(world, feet)) {
            brain.pressurePlateReadyTick = tick + 20L;
            return false;
        }

        int previousSelected = inventory.getSelectedSlot();
        int sourcePlateSlot = slot;
        boolean swappedToHotbar = sourcePlateSlot >= 9;
        boolean swappedBack = false;
        try {
            if (swappedToHotbar) {
                // The selected sword is moved to sourcePlateSlot and must be
                // returned in the finally block, even if placement fails.
                inventory.swapSlotWithHotbar(sourcePlateSlot);
                slot = previousSelected;
            }
            inventory.setSelectedSlot(slot);
            if (!world.setBlockState(feet, plateState, 3)) {
                brain.pressurePlateReadyTick = tick + 20L;
                return false;
            }
            BotPlacedBlockTracker.record(world, feet);
            ItemStack placedPlateStack = inventory.getStack(slot);
            if (!placedPlateStack.isEmpty()
                && Registries.ITEM.getId(placedPlateStack.getItem()).getPath().endsWith("pressure_plate")) {
                placedPlateStack.decrement(1);
            }
            world.playSound(null, feet, SoundEvents.BLOCK_STONE_PLACE,
                SoundCategory.BLOCKS, 0.9f, 1.0f);
            brain.pressurePlateReadyTick = -1;
            brain.pressurePlateTarget = null;
            return true;
        } finally {
            if (swappedToHotbar && !swappedBack) {
                inventory.swapSlotWithHotbar(sourcePlateSlot);
                swappedBack = true;
            }
            inventory.setSelectedSlot(previousSelected);
        }
    }

    private static void placeWaterBesideTargetWeb(ServerPlayerEntity bot, BlockPos targetFeet, long tick, Brain brain) {
        PlayerInventory inventory = bot.getInventory();
        int bucketSlot = findItem(bot, Items.WATER_BUCKET, 1);
        if (bucketSlot < 0) return;
        World world = bot.getEntityWorld();
        BlockPos[] candidates = {targetFeet.north(), targetFeet.south(), targetFeet.east(), targetFeet.west()};
        for (BlockPos pos : candidates) {
            if (!world.getBlockState(pos).isAir()) continue;
            if (!world.setBlockState(pos, Blocks.WATER.getDefaultState(), 2)) continue;
            BotPlacedBlockTracker.record(world, pos);
            inventory.setStack(bucketSlot, Items.BUCKET.getDefaultStack());
            brain.waterPos = pos.toImmutable();
            brain.waterPlacedTick = tick;
            brain.waterReturnTicks = 80;
            brain.waterSlot = bucketSlot;
            brain.waterPreviousSlot = inventory.getSelectedSlot();
            brain.waterSourceSlot = -1;
            brain.waterWasSwapped = false;
            world.playSound(null, pos, SoundEvents.ITEM_BUCKET_EMPTY, SoundCategory.BLOCKS, 1.0f, 1.0f);
            return;
        }
    }

    private static boolean isSwordKit(ServerPlayerEntity bot) {
        boolean sword = false;
        var inventory = bot.getInventory();
        for (int i = 0; i < Math.min(36, inventory.size()); i++) {
            ItemStack stack = inventory.getStack(i);
            if (stack.isEmpty()) continue;
            var item = stack.getItem();
            String path = Registries.ITEM.getId(item).getPath();
            if (path.endsWith("_sword")) sword = true;
            if (path.equals("shield") || path.equals("cobweb") || path.equals("wind_charge")
                || path.equals("mace") || path.equals("trident") || path.contains("spear")
                || path.contains("potion") || path.equals("splash_potion") || path.equals("lingering_potion")) {
                return false;
            }
        }
        return sword;
    }

    private static boolean hasUsableOpponentShield(LivingEntity target) {
        if (!(target instanceof PlayerEntity player)) return false;
        boolean shieldInHand = player.getMainHandStack().isOf(Items.SHIELD)
            || player.getOffHandStack().isOf(Items.SHIELD);
        if (!shieldInHand) return false;
        ItemStack shieldStack = player.getOffHandStack().isOf(Items.SHIELD)
            ? player.getOffHandStack() : player.getMainHandStack();
        return !player.getItemCooldownManager().isCoolingDown(shieldStack);
    }

    private static int countCobwebs(ServerPlayerEntity bot) {
        int count = 0;
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (!stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).getPath().equals("cobweb")) count += stack.getCount();
        }
        return count;
    }

    private static int findCobweb(ServerPlayerEntity bot) {
        PlayerInventory inventory = bot.getInventory();
        for (int i = 0; i < Math.min(36, inventory.size()); i++) {
            ItemStack stack = inventory.getStack(i);
            if (!stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).getPath().equals("cobweb")) return i;
        }
        return -1;
    }

    private static boolean isLeverOrButton(BlockState state) {
        String id = Registries.BLOCK.getId(state.getBlock()).getPath();
        return id.endsWith("lever") || id.endsWith("_button");
    }

    private static boolean isSafePlacement(World world, BlockPos pos) {
        BlockState existing = world.getBlockState(pos);
        if (!(existing.isAir() || existing.isOf(Blocks.SHORT_GRASS) || existing.isOf(Blocks.TALL_GRASS)
            || existing.isOf(Blocks.FERN) || existing.isOf(Blocks.LARGE_FERN))) return false;
        if (!hasNearbySupport(world, pos)) return false;
        BlockState state = Blocks.COBWEB.getDefaultState();
        return state.canPlaceAt(world, pos);
    }

    /**
     * Resolve an unsupported mid-air request to a supported block at the same X/Z.
     * Existing wall/ceiling/ground-supported requests are kept in place; otherwise
     * search downward for the first valid cell with actual adjacent solid support.
     */
    private static BlockPos findSupportedPlacement(World world, BlockPos requested) {
        if (isSafePlacement(world, requested)) return requested.toImmutable();
        for (int y = requested.getY() - 1; y >= world.getBottomY(); y--) {
            BlockPos candidate = new BlockPos(requested.getX(), y, requested.getZ());
            if (isSafePlacement(world, candidate)) return candidate.toImmutable();
        }
        return null;
    }

    /** Place, account for, and play the sound for one successfully placed cobweb. */
    private static BlockPos placeSupportedCobweb(ServerPlayerEntity bot, BlockPos requested) {
        World world = bot.getEntityWorld();
        BlockPos supported = findSupportedPlacement(world, requested);
        if (supported == null || countCobwebs(bot) <= 0
            || !world.setBlockState(supported, Blocks.COBWEB.getDefaultState(), 3)) return null;
        BotPlacedBlockTracker.record(world, supported);
        consumeItems(bot, Items.COBWEB, 1);
        world.playSound(null, supported, SoundEvents.BLOCK_COBWEB_PLACE,
            SoundCategory.BLOCKS, 1.0f, 1.0f);
        return supported;
    }

    private static boolean hasNearbySupport(World world, BlockPos pos) {
        for (BlockPos neighbor : new BlockPos[]{pos.down(), pos.up(), pos.north(), pos.south(), pos.east(), pos.west()}) {
            BlockState support = world.getBlockState(neighbor);
            if (support.isSolidBlock(world, neighbor) && !support.isOf(Blocks.COBWEB) && !support.isOf(Blocks.WATER)) return true;
        }
        return false;
    }

    /**
     * Returns a cobweb whose block volume intersects only the upper 0.3 blocks
     * of the bot's bounding box (the head-contact region). Feet/legs and adjacent
     * cobwebs are intentionally excluded.
     */
    private static BlockPos findCobwebTouchingHead(ServerPlayerEntity bot) {
        net.minecraft.util.math.Box body = bot.getBoundingBox();
        double headMinY = Math.max(body.minY, body.maxY - 0.3);
        net.minecraft.util.math.Box head = new net.minecraft.util.math.Box(
            body.minX, headMinY, body.minZ, body.maxX, body.maxY, body.maxZ
        );
        int minX = MathHelper.floor(head.minX);
        int minY = MathHelper.floor(head.minY);
        int minZ = MathHelper.floor(head.minZ);
        int maxX = MathHelper.floor(head.maxX - 1.0E-7);
        int maxY = MathHelper.floor(head.maxY - 1.0E-7);
        int maxZ = MathHelper.floor(head.maxZ - 1.0E-7);
        World world = bot.getEntityWorld();

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (world.getBlockState(pos).isOf(Blocks.COBWEB)
                        && head.intersects(x, y, z, x + 1.0, y + 1.0, z + 1.0)) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    private static boolean worldBlockIsCobweb(LivingEntity entity, BlockPos pos) {
        return entity.getEntityWorld().getBlockState(pos).isOf(Blocks.COBWEB);
    }

    private static boolean isTargetInFront(ServerPlayerEntity bot, LivingEntity target) {
        double yaw = Math.toRadians(bot.getYaw());
        Vec3d forward = new Vec3d(-Math.sin(yaw), 0.0, Math.cos(yaw));
        Vec3d toTarget = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        if (toTarget.lengthSquared() < 1.0E-6) return true;
        return forward.dotProduct(toTarget.normalize()) > 0.0;
    }

    private static boolean isFood(ItemStack stack) {
        if (stack.isEmpty()) return false;
        String id = Registries.ITEM.getId(stack.getItem()).getPath();
        return id.contains("apple") || id.contains("bread") || id.contains("beef")
            || id.contains("porkchop") || id.contains("chicken") || id.contains("mutton")
            || id.contains("rabbit") || id.contains("fish") || id.contains("potato")
            || id.contains("carrot") || id.contains("stew") || id.contains("cookie")
            || id.contains("melon") || id.contains("chorus_fruit") || id.contains("beetroot")
            || id.contains("pie") || id.contains("berries") || id.contains("kelp")
            || id.contains("honey_bottle") || id.contains("rotten_flesh") || id.contains("spider_eye");
    }

    private static BlockPos behindTarget(LivingEntity target) {
        double yaw = Math.toRadians(target.getYaw());
        double x = target.getX() + Math.sin(yaw) * 0.9;
        double z = target.getZ() - Math.cos(yaw) * 0.9;
        return BlockPos.ofFloored(x, target.getY(), z);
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

    /** Called by combat tracking only when the target's health actually drops from a bot hit. */
    public static void recordSuccessfulHit(ServerPlayerEntity bot, LivingEntity target) {
        if (bot == null || target == null) return;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuidAsString(), ignored -> new Brain());
        if (!target.getUuid().equals(brain.target)) {
            brain.target = target.getUuid();
            brain.successfulHitsSinceHitweb = 0;
            brain.nextHitWebAt = nextHitWebThreshold();
        }
        brain.successfulHitsSinceHitweb++;
    }

    private static int nextHitWebThreshold() {
        return switch (RANDOM.nextInt(3)) {
            case 0 -> 6;
            case 1 -> 8;
            default -> 10;
        };
    }

    private static boolean chance(int percent) {
        return RANDOM.nextInt(100) < Math.max(0, Math.min(100, percent));
    }
}
