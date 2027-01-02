package com.jerinex.bot.bot;

import com.jerinex.bot.config.BotConfig;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.PotionContentsComponent;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.server.network.ServerPlayerEntity;
import com.jerinex.bot.config.PvpServerMode;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class BotAiController {
    private static final Map<String, UUID> TARGETS = new HashMap<>();
    private static final Map<String, UUID> REVENGE_TARGETS = new HashMap<>();
    private static final Map<String, Map<UUID, Long>> RECENT_ATTACKERS = new HashMap<>();
    // Consecutive incoming hits by one attacker, reset only when that bot lands a hit back.
    private static final Map<String, Map<UUID, Integer>> INCOMING_HIT_STREAKS = new HashMap<>();
    private static final Map<String, Boolean> KIT_CACHE = new HashMap<>();
    private static final Map<String, Long> KIT_CHECK_TICKS = new HashMap<>();
    private static final Map<String, Long> ARMOR_CHECK_TICKS = new HashMap<>();
    private static final Map<String, UUID> TARGET_CACHE = new HashMap<>();
    private static final Map<String, UUID> BASE_TARGETS = new HashMap<>();
    private static final Map<String, Long> TARGET_SCAN_TICKS = new HashMap<>();
    private static final Map<String, State> STATES = new HashMap<>();
    private static final Map<String, OpponentWebDodgeState> OPPONENT_WEB_DODGES = new HashMap<>();

    private static final class OpponentWebDodgeState {
        UUID target;
        int lastCobwebCount = -1;
        final java.util.Set<BlockPos> knownWebs = new java.util.HashSet<>();
        long dodgeUntil = -1L;
        double sideX, sideZ;
    }
    private static final Map<UUID, BoostAssignment> ACTIVE_BOOSTS = new HashMap<>();
    private static final Map<UUID, Long> BOOST_RECALC_TICKS = new HashMap<>();
    private static final Map<String, Long> ATTACKER_SCAN_TICKS = new HashMap<>();
    private static final Map<String, UUID> TEMP_DEFENSE_TARGETS = new HashMap<>();
    private static final Map<String, Long> DEFENSE_IGNORE_UNTIL = new HashMap<>();
    private static final Map<String, Long> TEAMMATE_RESCUE_SCAN_TICKS = new HashMap<>();
    private static final Map<String, UUID> TEAMMATE_RESCUE_CACHE = new HashMap<>();
    private static final Map<String, DurabilityComparison> DURABILITY_COMPARISONS = new HashMap<>();
    private static final long DURABILITY_REFRESH_TICKS = 10;
    private static final Random RANDOM = new Random();
    private static final Logger LOGGER = Logger.getLogger(BotAiController.class.getName());
    private static long serverTick;

    private BotAiController() {}

    public static long currentTick() { return serverTick; }

    private record BoostAssignment(UUID boostedBot, UUID opponent) {}

    private record DurabilityComparison(UUID targetId, long checkedTick, int botRemaining, int targetRemaining) {
        boolean botHasAdvantage() {
            return botRemaining > targetRemaining;
        }
    }

    private static final class State {
        UUID target;
        float botHealth;
        float targetHealth;
        long lastCombatTick;
        long encounterTick;
        int openingDelay;
        int hitSelectTicks;
        int hitSelectRangeTicks;
        int uppercutDelay;
        int movementTicks;
        int movementMode; // 0 approach, 1 backpedal, 2 left, 3 right
        int groundHitPause;
        int comboWhiff;
        int hitsSinceJumpReset;
        int nextRandomJumpAt = 4 + RANDOM.nextInt(7);
        long nextDisengageTick;
        long disengageUntil;
        int hitsSinceSideHit;
        boolean hitSelect;
        boolean pCritGate;
        boolean pCritJumpStarted;
        boolean pCritWasAirborne;
        boolean critJumpPending;
        int critSprintReleaseTicks;
        boolean hitSelectCounterHit;
        int jukeStep;
        int targetRetreatTicks;
        double previousTargetDistance = -1.0;
        long nextJukeTick;
        int successfulHitsInCombo;
        boolean firstEncounter = true;
        boolean mediumShortOpening;
        boolean encounterActive;
        boolean repositionSequence;
        boolean wasWithinBackstabRange;
        int neutralStrafeTicks;
        int neutralStrafeSign = 1;
        int reactionTicks;
        boolean wasInAttackRange;
        int comboTakenCount;
        int preferredStrafeSign = RANDOM.nextFloat() < 0.60f ? -1 : 1;
        int lastStrafeSign;
        int strafeNeutralTicks;
        float lastTargetYaw;
        boolean targetYawInitialized;
        int attackLockoutTicks;
        int aimOffsetTicks;
        int closeAimMissTicks;
        int closeMissCooldown;
        float closeMissYaw;
        float closeMissPitch;
        int sneakhitTicks;
        boolean sneakNextAttack;
        int aimDisabledTicks;
        int attackDisabledTicks;
        int obstacleJumpCooldown;
        int cobwebDodgeCooldown;
        int mediumRetreatMisses;
        boolean mediumRetreatTriggered;
        int mediumHitsSinceAimDrop;
        int mediumAimDropAfter = 2 + RANDOM.nextInt(3);
        int mediumSuccessfulHits;
        double mediumRolledRange = 2.6;
        boolean forwardReachCondition;
        boolean fakeRangeSwingAttempted;
        boolean forwardShortReach;
        boolean closeMissRolled;
        boolean antiStrafeRolled;
        int initialRangeTicks;
        int positioningSideSign = RANDOM.nextBoolean() ? -1 : 1;
        int uppercutHitsCount;
        int uppercutHitsRequired = 3 + RANDOM.nextInt(5);
        boolean uppercutAwaitingNextHit;
        boolean uppercutInterrupted;
        boolean uppercutReady;
        boolean wasSprintFallingAttack;
        boolean lastAttackWasSprint;
        boolean fallingTechLandingPending;
        boolean positioningForBackstab;
        boolean positioningForSideHit;
        int positioningTicks;
        int hitSelectPunishDelay;
        boolean fallingSprintTechAttack;
        boolean positioningJump;
        boolean lowHealthMissActive;
        boolean panicRetreatActive;
        int panicRetreatTicks;
        int baitTicks;
        int baitSpinTicks;
        boolean critChainActive;
        boolean smartHardBurst;
        int smartHardHitsRemaining;
        long smartHardNextRollTick;
        long nextAggroRollTick;
        boolean targetSwingWasActive;
        boolean targetSwingCandidate;
        float previousTargetCooldown;
        long lastBotDamageTick;
        double aimOffsetX;
        double aimOffsetY;
        double aimOffsetZ;
        final Deque<Long> hitsTaken = new ArrayDeque<>();
        int enemyShieldHoldTicks;
        boolean dogpileShieldBreakRolled;
        int shieldPressureHits;
        int nextShieldTrapHit = 2 + RANDOM.nextInt(4);
        int axeBreakDelay = -1;
        int shieldBreakWaitTicks = -1;
        int shieldBreakCooldownTicks;
        int shieldStunDelay = -1;
        boolean shieldStunReady;
        boolean unshieldPunishReady;
        int botShieldLockTicks;
        int botShieldTicks;
        int botShieldMaxTicks = 40;
        int botShieldCooldownTicks;
        int targetShieldDisabledTicks;
        int botShieldDisabledTicks;
        boolean shieldRangeAdaptRolled;
        boolean dropShieldForSpacing;
        boolean botShielding;
        boolean axeBreakReady;
        boolean firstShieldJumpStarted;
        boolean firstShieldJumpDone;
        boolean targetWasEating;
        boolean autoEating;
        boolean skipOpeningShield;
        boolean backstabPositioned;
        int backstabHits;
        int backstabStopAfterHits;
        boolean armorDisadvantageMode;
        int armorDisengageHitThreshold = 2 + RANDOM.nextInt(3);
        int armorEatHitThreshold = 1 + RANDOM.nextInt(3);
        int armorEatHitBaseline;
        long nextArmorEatTick;
        long nextAutoPotionTick;
        int potionPhase;
        int potionSourceSlot = -1;
        int potionHotbarSlot = -1;
        int potionPreviousSlot = -1;
        boolean potionWasSwapped;
        float potionPreviousPitch;
        long potionActionTick;
        int windHealPhase;
        BlockPos windHealWaterFloor;
        int underwaterEatPrepTicks;
        float underwaterEatPreviousPitch;
        boolean underwaterEatPreparing;
        int waterEscapePhase;
        int waterEscapeTicks;
        int windHealSlot = -1;
        int windHealPreviousSlot = -1;
        float windHealPreviousPitch;
        int windHealTicks;
        int windHealFoodUsesRemaining;
        int windHealFoodSlot = -1;
        int windHealFoodPreviousSlot = -1;
        int windHealFoodSourceSlot = -1;
        boolean windHealFoodWasSwapped;
        boolean windHealThenEat;
        int windHealSourceSlot = -1;
        boolean windHealChargeWasSwapped;
        boolean windChargeAttackPending;
        long nextWindchargeAttackTick;
        long nextWindchargeHealTick;
        boolean windHealGroundEatUsed;
        int autoEatUsesRemaining;
        boolean autoEatWasUsing;
        int autoEatPreviousSlot = -1;
        int autoEatSourceSlot = -1;
        boolean autoEatWasSwapped;
        int axeBreakReadyTicks;
        int shieldBreakPlan = -1; // Hard: 0 axe, 1 wait, 2 flank, 3 pressure.
        long lastObservedTargetSwingTick = -1;
        int observedTargetSwingInterval = 10;
        int observedTargetSwingSamples;
        double learnedTargetAttackDistance = 2.8;
        int longReachHitStreak;
        int adaptiveShieldTicks;
        int targetAxeHoldTicks;
        boolean firstEncounterAxeActive;
        boolean firstEncounterAxeUsed;
        int firstEncounterAxeHits;
        int firstEncounterAxeHitsRequired;
        int shieldCounterCooldownTicks;
        int shieldCounterReshieldTicks;
        boolean shieldCounterJumped;
        boolean shieldCounterReady;
        int postAttackShieldTicks;
        int sixBlockJumpCooldownTicks;
        boolean sixBlockJumpPending;
        int pressureTrapStrafeTicks;
        boolean pressureTrapSneaking;
        int pressureTrapStrafeSign = RANDOM.nextBoolean() ? -1 : 1;
        long goldenAppleAggroUntil;
        int smartBackTicks;
        int smartSpinTicks;
        int smartLongSpinTicks;
        boolean smartSpinAxePending;
        int smartAnnoyingTicks;
        int smartAnnoyingHits;
        int smartAnnoyingHitsRequired = 2 + RANDOM.nextInt(2);
        int smartWebHealCooldown;
        boolean smartWasCobwebbed;
        int smartStrafeTicks;
        int smartHitStrafeTicks;
        int smartPreSwingFeintCooldown;
        int smartWebJumpCooldown;
        int smartShieldTicks;
        int smartShieldCooldown;
        int smartHitsSinceShield;
        int smartShieldHitsRequired = 1 + RANDOM.nextInt(2);
        int smartLockInTicks;
        int smartArmorBreakTicks;
        int smartTargetArmorPieces = -1;
        Vec3d smartPreviousTargetVelocity = Vec3d.ZERO;
        boolean smartHasPreviousTargetVelocity;
        float smartPreviousTargetHealth = -1.0f;
        int smartEncounterHits;
        int smartPostHitRetreatTicks;
        int smartHardBurstTicks;
        int smartHardBurstCooldown;
        boolean smartForceWindHealEat;
        boolean smartOffensiveDisengage;
        boolean smartWindHealCloseRange;
        long smartLastHitTick = -1000;
        double smartLastHitDistance;
    }

    public static boolean isCombatTargetAllowed(LivingEntity target) {
        if (target == null || !target.isAlive()) return false;
        if (target instanceof ServerPlayerEntity player) {
            GameMode mode = player.interactionManager.getGameMode();
            return mode != GameMode.CREATIVE && mode != GameMode.SPECTATOR;
        }
        return true;
    }

    public static void setTarget(String botName, PlayerEntity target) {
        if (!isCombatTargetAllowed(target)) return;
        String id = key(botName);
        TARGETS.put(id, target.getUuid());
        BASE_TARGETS.put(id, target.getUuid());
        TARGET_CACHE.put(id, target.getUuid());
        TARGET_SCAN_TICKS.put(id, serverTick);
        STATES.remove(id);
    }

    private static boolean tickOpponentCobwebDodge(ServerPlayerEntity bot, LivingEntity target, String id, long tick) {
        if (!(target instanceof PlayerEntity opponent) || !opponent.isAlive()
            || bot.squaredDistanceTo(opponent) > 100.0) {
            OPPONENT_WEB_DODGES.remove(id);
            return false;
        }
        OpponentWebDodgeState state = OPPONENT_WEB_DODGES.computeIfAbsent(id, ignored -> new OpponentWebDodgeState());
        if (!opponent.getUuid().equals(state.target)) {
            state.target = opponent.getUuid();
            state.lastCobwebCount = countCobwebItems(opponent);
            state.knownWebs.clear();
            collectOpponentWebs(opponent, state.knownWebs);
            state.dodgeUntil = -1L;
        }

        java.util.Set<BlockPos> currentWebs = new java.util.HashSet<>();
        collectOpponentWebs(opponent, currentWebs);
        int currentCount = countCobwebItems(opponent);
        boolean newPhysicalWeb = currentWebs.stream().anyMatch(pos -> !state.knownWebs.contains(pos));
        boolean consumedWeb = state.lastCobwebCount >= 0 && currentCount < state.lastCobwebCount;
        if (newPhysicalWeb && consumedWeb) {
            double dx = opponent.getX() - bot.getX();
            double dz = opponent.getZ() - bot.getZ();
            double length = Math.sqrt(dx * dx + dz * dz);
            if (length > 1.0E-4) {
                double sign = RANDOM.nextBoolean() ? 1.0 : -1.0;
                state.sideX = (-dz / length) * sign;
                state.sideZ = (dx / length) * sign;
                state.dodgeUntil = tick + 4L;
            }
        }
        state.knownWebs.clear();
        state.knownWebs.addAll(currentWebs);
        state.lastCobwebCount = currentCount;

        if (tick > state.dodgeUntil) return false;
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        Vec3d velocity = bot.getVelocity();
        bot.setVelocity(state.sideX * 0.22, velocity.y, state.sideZ * 0.22);
        return true;
    }

    private static int countCobwebItems(PlayerEntity player) {
        int count = 0;
        for (int i = 0; i < Math.min(36, player.getInventory().size()); i++) {
            ItemStack stack = player.getInventory().getStack(i);
            if (stack.isOf(Items.COBWEB)) count += stack.getCount();
        }
        return count;
    }

    private static void collectOpponentWebs(PlayerEntity opponent, java.util.Set<BlockPos> result) {
        BlockPos center = opponent.getBlockPos();
        var world = opponent.getEntityWorld();
        for (int x = -2; x <= 2; x++) {
            for (int y = -2; y <= 2; y++) {
                for (int z = -2; z <= 2; z++) {
                    BlockPos pos = center.add(x, y, z);
                    if (world.getBlockState(pos).isOf(Blocks.COBWEB)) result.add(pos.toImmutable());
                }
            }
        }
    }

    public static void recordDamage(ServerPlayerEntity bot, LivingEntity attacker) {
        recordDamage(bot, attacker, false);
    }

    public static void recordDamage(ServerPlayerEntity bot, LivingEntity attacker, boolean shieldBlocked) {
        JumpController.onBotDamaged(bot, attacker);
        if (bot != null && attacker != null && attacker != bot && isCombatTargetAllowed(attacker) && !isFriendly(bot, attacker)) {
            String id = key(bot.getName().getString());
            RECENT_ATTACKERS.computeIfAbsent(id, ignored -> new HashMap<>()).put(attacker.getUuid(), serverTick);
            Map<UUID, Integer> streaks = INCOMING_HIT_STREAKS.computeIfAbsent(id, ignored -> new HashMap<>());
            int consecutiveHits = streaks.getOrDefault(attacker.getUuid(), 0) + 1;
            streaks.put(attacker.getUuid(), consecutiveHits);
            // One stray hit is not enough to force a target switch. Two consecutive
            // hits from the same opponent, with no landed bot hit between them, are.
            if (consecutiveHits >= 2) {
                REVENGE_TARGETS.put(id, attacker.getUuid());
                TARGET_CACHE.put(id, attacker.getUuid());
                TARGET_SCAN_TICKS.put(id, serverTick);
            }
            CobwebController.recordDamage(bot);
            if (consecutiveHits >= 2) TARGET_SCAN_TICKS.remove(id); // Refresh target immediately after the second hit.
            State state = STATES.get(id);
            if (state != null && (combatDifficulty(bot).equals("hard") || combatDifficulty(bot).equals("nn"))) {
                double incomingHitDistance = attacker.distanceTo(bot);
                if (incomingHitDistance >= 2.7 && incomingHitDistance <= 3.05) {
                    state.longReachHitStreak++;
                    if (state.longReachHitStreak >= 3) {
                        // The opponent repeatedly connects at near-max vanilla reach.
                        // Match that spacing and remove the bot's artificial reaction gates.
                        state.learnedTargetAttackDistance = 3.0;
                        state.observedTargetSwingInterval = 2;
                        state.adaptiveShieldTicks = 0;
                        state.reactionTicks = 0;
                        state.openingDelay = 0;
                        state.hitSelectPunishDelay = 0;
                        state.attackDisabledTicks = 0;
                    }
                } else {
                    state.longReachHitStreak = 0;
                }
            }
            if (state != null && (shieldBlocked || state.botShielding || bot.isUsingItem()) && hasAxeOrMace(attacker)) {
                state.botShieldDisabledTicks = Math.max(state.botShieldDisabledTicks, 100);
                state.botShieldCooldownTicks = Math.max(state.botShieldCooldownTicks, 100);
                bot.getItemCooldownManager().set(Items.SHIELD.getDefaultStack(), 100);
                bot.clearActiveItem();
                state.botShielding = false;
                state.botShieldLockTicks = 0;
            }
            if (attacker instanceof PlayerEntity && attacker.isSprinting()
                && combatDifficulty(bot).equals("medium") && state != null) {
                state.aimDisabledTicks = Math.max(state.aimDisabledTicks, 2);
                state.mediumHitsSinceAimDrop = 0;
            }
        }
    }

    /** Most recent living attacker recorded from actual damage to this bot. */
    public static LivingEntity getRecentAttacker(ServerPlayerEntity bot, Class<? extends LivingEntity> type, long maxAge) {
        if (bot == null) return null;
        Map<UUID, Long> attackers = RECENT_ATTACKERS.get(key(bot.getName().getString()));
        if (attackers == null) return null;
        UUID selected = null;
        long newest = Long.MIN_VALUE;
        for (Map.Entry<UUID, Long> entry : attackers.entrySet()) {
            long age = serverTick - entry.getValue();
            if (age < 0 || age > maxAge || entry.getValue() <= newest) continue;
            Entity entity = bot.getEntityWorld().getEntity(entry.getKey());
            if (entity instanceof LivingEntity living && living.isAlive() && type.isInstance(living)) {
                selected = entry.getKey();
                newest = entry.getValue();
            }
        }
        Entity entity = selected == null ? null : bot.getEntityWorld().getEntity(selected);
        return entity instanceof LivingEntity living ? living : null;
    }

    public static void clearTarget(String botName) {
        String id = key(botName);
        stop(BotManager.get(botName));
        CartPvpController.reset(BotManager.get(botName));
        EmergencyTotemController.reset(BotManager.get(botName));
        TARGETS.remove(id);
        STATES.remove(id);
        KIT_CACHE.remove(id);
        KIT_CHECK_TICKS.remove(id);
        ARMOR_CHECK_TICKS.remove(id);
        TARGET_CACHE.remove(id);
        BASE_TARGETS.remove(id);
        TARGET_SCAN_TICKS.remove(id);
        REVENGE_TARGETS.remove(id);
        RECENT_ATTACKERS.remove(id);
        INCOMING_HIT_STREAKS.remove(id);
        TEMP_DEFENSE_TARGETS.remove(id);
        DEFENSE_IGNORE_UNTIL.remove(id);
        DURABILITY_COMPARISONS.remove(id);
    }

    public static void resetBotState(String botName) {
        ServerPlayerEntity bot = BotManager.get(botName);
        stop(bot);
        SmartMendingController.reset(bot);
        CartPvpController.reset(bot);
        EmergencyTotemController.reset(bot);
        IncomingWindchargeController.reset(bot);
        STATES.remove(key(botName));
        TEMP_DEFENSE_TARGETS.remove(key(botName));
        DEFENSE_IGNORE_UNTIL.remove(key(botName));
        DURABILITY_COMPARISONS.remove(key(botName));
    }

    public static void removeState(String botName) {
        ServerPlayerEntity bot = BotManager.get(botName);
        stop(bot);
        CartPvpController.reset(bot);
        EmergencyTotemController.reset(bot);
        IncomingWindchargeController.reset(bot);
        TARGETS.remove(key(botName));
        STATES.remove(key(botName));
        TEMP_DEFENSE_TARGETS.remove(key(botName));
        DEFENSE_IGNORE_UNTIL.remove(key(botName));
        DURABILITY_COMPARISONS.remove(key(botName));
    }

    public static void tick(MinecraftServer server) {
        serverTick++;
        // Complete asynchronous /nexbot jump setup (target rebind + invisibility) once bots register.
        JumpController.tick(server);
        if (!BotConfig.get().combatEnabled) {
            for (ServerPlayerEntity bot : BotManager.all()) {
                if (bot == null) continue;
                String botId = key(bot.getName().getString());
                CobwebController.cancelTemporaryActions(bot);
                CartPvpController.reset(bot);
                EmergencyTotemController.reset(bot);
                IncomingWindchargeController.reset(bot);
                BlockChaseController.reset(bot);
                MountainChaseController.reset(bot);
                State activeState = STATES.get(botId);
                if (activeState != null && activeState.windHealPhase > 0) {
                    finishWindchargeHeal(bot, activeState);
                }
                stop(bot);
                SmartMendingController.reset(bot);
                STATES.remove(botId);
            }
            return;
        }
        for (ServerPlayerEntity bot : BotManager.all()) {
            if (bot == null || !bot.isAlive()) continue;
            // JumpController owns position, rotation, gliding and rockets during
            // the Elytra event. Running combat AI here overwrites its flight input.
            if (JumpController.isElytraActive(bot)) continue;
            // Keep the swimming movement state active for server-side bots; otherwise
            // their normal ground locomotion input is ignored when they enter water.
            if (bot.isTouchingWater()) {
                bot.setSwimming(true);
                if (bot.getVelocity().horizontalLengthSquared() < 0.0025) {
                    Vec3d swim = new Vec3d(-Math.sin(Math.toRadians(bot.getYaw())), 0.0,
                        Math.cos(Math.toRadians(bot.getYaw()))).multiply(0.12);
                    bot.setVelocity(swim.x, Math.max(0.04, bot.getVelocity().y), swim.z);
                }
            }

            // Keep reusable combat supplies in the hotbar as stacks run low or empty.
            if (serverTick % 5 == 0) InventoryRefillController.tick(bot);
            String id = key(bot.getName().getString());
            recordNearbyAttackers(bot, id);
            LivingEntity target = getCachedTarget(bot, id);
            target = resolveTemporaryDefenseTarget(bot, id, target);
            // Smart Mending owns the tick while repairing or creating safe distance.
            if (SmartMendingController.tick(bot, target, serverTick)) continue;
            // A committed mine-chase owns the bot's movement and item use. Run it
            // before any cobweb utility so hitweb/web-bubble logic cannot place a web
            // under the miner or interrupt its tunnel route.
            boolean miningChaseOwnsBot = AdvancedChaseController.tick(bot, target, serverTick);
            if (miningChaseOwnsBot) continue;
            // React only to a real opponent cobweb placement (inventory decrease + new world block).
            // This intentionally does not react to predicted/hit/stun web logic or the bot's own web bubble.
            boolean currentlyEatingFood = bot.isUsingItem() && !bot.getActiveItem().isEmpty()
                && isFoodItem(Registries.ITEM.getId(bot.getActiveItem().getItem()).getPath());
            if (!currentlyEatingFood && tickOpponentCobwebDodge(bot, target, id, serverTick)) continue;
            // NN combat stays in the main combat loop. Do not run the old water-to-web
            // experiment: its water source can wash away the opponent's existing cobweb.
            // Pressure-plate webbing must run before the trapped-target combat branch;
            // that branch intentionally skips ordinary utility placement.
            if (CobwebController.tickPressurePlateWebbing(bot, target, serverTick)) continue;
            boolean trappedTarget = isPressurePlateWebbed(target);
            if (trappedTarget) {
                // A trapped opponent is a combat-only window: cancel item use and
                // suppress every utility/action controller that can steal the attack tick.
                PearlPvpController.cancelForTrappedTarget(bot);
                // Keep an emergency food use running even while the opponent is trapped.
                boolean usingFoodForSurvival = bot.isUsingItem() && !bot.getActiveItem().isEmpty()
                    && isFoodItem(Registries.ITEM.getId(bot.getActiveItem().getItem()).getPath());
                if (bot.isUsingItem() && !usingFoodForSurvival) bot.clearActiveItem();
            } else {
                if (PearlPvpController.tick(bot, target, serverTick)) continue;
                // Mace threat checks are handled before other action owners.
                if (MaceThreatController.tick(bot, target, serverTick)) continue;
            }
            boolean mediumDurabilityAdvantage = hasMediumDurabilityAdvantage(bot, target, id);
            State priorState = STATES.get(id);
            boolean activeFoodUse = bot.isUsingItem() && !bot.getActiveItem().isEmpty()
                && isFoodItem(Registries.ITEM.getId(bot.getActiveItem().getItem()).getPath());
            double priorDistance = target == null ? 0.0 : Math.sqrt(bot.squaredDistanceTo(target));
            // Universal survival rule: once food use begins, utility webbing and
            // non-emergency item reactions must not steal the eating ticks.
            if (activeFoodUse && target != null) {
                State eatingState = STATES.get(id);
                if (eatingState != null) {
                    moveBackwardWhileEating(bot, target);
                    if (eatingState.autoEating) eatingState.autoEatWasUsing = true;
                }
            }
            boolean targetEatingBeforeMining = target != null && target.isUsingItem()
                && !target.getActiveItem().isEmpty()
                && isFoodItem(Registries.ITEM.getId(target.getActiveItem().getItem()).getPath())
                && bot.getHealth() < target.getHealth();
            boolean needsFoodBeforeMining = activeFoodUse
                || (bot.getHungerManager().getFoodLevel() < 20
                    && (bot.getHealth() <= 12.0f
                        || (bot.getHealth() <= 10.0f && countNearbyOpponents(bot, 4.0) >= 2)
                        || (target != null && priorDistance >= 6.0)
                        || targetEatingBeforeMining
                        || (priorState != null && priorState.armorDisadvantageMode
                            && serverTick >= priorState.nextArmorEatTick
                            && priorState.hitsTaken.size() - priorState.armorEatHitBaseline >= priorState.armorEatHitThreshold)));
            // Own-web escape is unconditional, even when the opponent is trapped.
            // Healing and offensive actions wait until the bot is physically free.
            if (isCobwebbed(bot)) {
                IncomingWindchargeController.cancelIfCobwebbed(bot);
                if (CobwebController.tickWateringAway(bot, combatDifficulty(bot), serverTick,
                    false, mediumDurabilityAdvantage)) continue;
                if (trySmartNaturalWebEscape(bot)) continue;
                if (bot.isUsingItem() && !bot.getActiveItem().isEmpty()
                    && isFoodItem(Registries.ITEM.getId(bot.getActiveItem().getItem()).getPath())) {
                    bot.stopUsingItem();
                }
                stop(bot);
                continue;
            }
            if (!trappedTarget) {
                IncomingWindchargeController.cancelIfCobwebbed(bot);
                // Critical food takes priority over optional web bubbles and mining
                // once the bot is free of cobwebs.
                boolean criticalFoodPriority = needsFoodBeforeMining && hasFoodInInventory(bot);
                if (!criticalFoodPriority) {
                    if (!needsFoodBeforeMining
                        && CobwebController.tickWebBubble(bot, target, combatDifficulty(bot), serverTick)) continue;
                    if (!needsFoodBeforeMining
                        && CobwebController.tickDefensiveMining(bot, serverTick, needsFoodBeforeMining)) continue;
                    if (isSmart(bot) && priorState != null) {
                        if (isCobwebbed(bot)) priorState.smartWasCobwebbed = true;
                        else if (priorState.smartWasCobwebbed && hasItem(bot, "water_bucket")) {
                            priorState.smartWasCobwebbed = false;
                            if (tickSmartWebPunish(bot, target, priorState)) continue;
                        }
                    }
                    boolean smartWateringAllowed = true;
                    if (isSmart(bot)) {
                        boolean bothWebbedClose = target != null && isCobwebbed(bot) && isCobwebbed(target)
                            && priorDistance <= 3.0;
                        boolean justLandedLongHit = priorState != null
                            && serverTick - priorState.smartLastHitTick <= 2
                            && priorState.smartLastHitDistance >= 2.6;
                        boolean closeShielding = target != null && priorDistance <= 3.0
                            && target.isBlocking() && RANDOM.nextFloat() < 0.35f;
                        smartWateringAllowed = !bothWebbedClose && !justLandedLongHit
                            && (priorDistance >= 3.1 || closeShielding);
                    }
                    if (!needsFoodBeforeMining && smartWateringAllowed
                        && CobwebController.tickWateringAway(bot, combatDifficulty(bot),
                            serverTick, false, mediumDurabilityAdvantage)) continue;
                    if (IncomingWindchargeController.tick(bot, serverTick)) continue;
                }
            }
            if (BotConfig.forBot(bot.getName().getString()).autoArmorEnabled
                && serverTick - ARMOR_CHECK_TICKS.getOrDefault(id, serverTick - 10) >= 10) {
                equipBestArmor(bot);
                ARMOR_CHECK_TICKS.put(id, serverTick);
            }
            if (!isSwordKitCached(bot, id) && !hasCobwebItem(bot)) {
                stop(bot);
                continue;
            }
            if (target != null && target.isAlive() && serverTick % 5 == 0 && MountainChaseController.tick(bot, target)) continue;
            if (TeamFollowController.tick(bot, target)) continue;
            if (tickBoosting(bot, target)) continue;
            if (target == null || !target.isAlive()) {
                MountainChaseController.reset(bot);
                BlockChaseController.reset(bot);
                State healingState = STATES.get(id);
                if (healingState != null && healingState.windHealPhase > 0) finishWindchargeHeal(bot, healingState);
                stop(bot);
                STATES.remove(id);
                continue;
            }


            EmergencyTotemController.tick(bot);
            if (CartPvpController.tick(bot, target, serverTick)) continue;

            State state = STATES.get(id);
            if (state == null) {
                state = newState(bot, target);
                STATES.put(id, state);
            }
            if (tickUnderwaterEscape(bot, state)) continue;
            if (!target.getUuid().equals(state.target)) {
                state = newState(bot, target);
                STATES.put(id, state);
            }
            // A trapped target cancels any prior wind-charge healing selection immediately.
            if (trappedTarget && state.windHealPhase > 0 && !MaceController.isComboActive(bot)) {
                finishWindchargeHeal(bot, state);
                state.windChargeAttackPending = false;
            }
            // Give survival healing first refusal. Otherwise a shield/cobweb mace
            // opportunity can repeatedly take ownership before the wind-charge heal
            // ever gets a chance to start or finish.
            if (isSmart(bot) && state.smartWebHealCooldown > 0) state.smartWebHealCooldown--;
            if (isSmart(bot) && bot.getHealth() <= 4.0f && target.getHealth() > bot.getHealth()
                && state.smartWebHealCooldown <= 0 && tickSmartWebHeal(bot, target, state)) continue;
            // Let every difficulty use a defensive wind-charge launch before eating
            // when tickWindchargeHeal has identified a safe pre-eat opportunity.
            if (!trappedTarget && !MaceController.isComboActive(bot)
                && tickWindchargeHeal(bot, target, state)) continue;
            // Always tick the mace controller: gating this call on already holding a
            // mace meant bots with a mace in their inventory could never start a combo.
            if (MaceController.tick(bot, target, serverTick, server)) continue;
            updateCombatSignals(bot, target, state);
            boolean targetEatingGoldenApple = target.isUsingItem() && !target.getActiveItem().isEmpty()
                && (Registries.ITEM.getId(target.getActiveItem().getItem()).getPath().equals("golden_apple")
                    || Registries.ITEM.getId(target.getActiveItem().getItem()).getPath().equals("enchanted_golden_apple"));
            double targetDistance = Math.sqrt(bot.squaredDistanceTo(target));
            if (targetEatingGoldenApple && targetDistance <= 5.0) {
                state.goldenAppleAggroUntil = serverTick + 60;
                state.critChainActive = true;
            }
            if (serverTick <= state.goldenAppleAggroUntil && targetDistance <= 5.0) state.critChainActive = true;
            if (state.botShieldLockTicks > 0) state.botShieldLockTicks--;
            if (state.targetShieldDisabledTicks > 0) state.targetShieldDisabledTicks--;
            if (state.botShieldDisabledTicks > 0) state.botShieldDisabledTicks--;
            if (state.shieldBreakCooldownTicks > 0) state.shieldBreakCooldownTicks--;
            if (state.shieldCounterCooldownTicks > 0) state.shieldCounterCooldownTicks--;
            if (state.shieldCounterReshieldTicks > 0) state.shieldCounterReshieldTicks--;
            if (state.postAttackShieldTicks > 0) state.postAttackShieldTicks--;
            if (state.sixBlockJumpCooldownTicks > 0) state.sixBlockJumpCooldownTicks--;
            if (state.botShieldCooldownTicks > 0) state.botShieldCooldownTicks--;
            if (state.axeBreakReady && state.axeBreakReadyTicks > 0 && --state.axeBreakReadyTicks == 0) {
                state.axeBreakReady = false;
                state.shieldBreakCooldownTicks = Math.max(state.shieldBreakCooldownTicks, 10);
                equipBestSword(bot);
            }
            if (state.shieldStunDelay > 0 && --state.shieldStunDelay == 0) state.shieldStunReady = true;
            while (!state.hitsTaken.isEmpty() && serverTick - state.hitsTaken.peekFirst() > 40) {
                state.hitsTaken.removeFirst();
            }
            state.comboTakenCount = state.hitsTaken.size();

            if (state.closeAimMissTicks > 0) state.closeAimMissTicks--;
            if (state.closeMissCooldown > 0) state.closeMissCooldown--;
            if (state.aimDisabledTicks > 0) state.aimDisabledTicks--;
            if (state.attackDisabledTicks > 0) state.attackDisabledTicks--;
            if (state.obstacleJumpCooldown > 0) state.obstacleJumpCooldown--;
            if (state.hitSelectPunishDelay > 0) state.hitSelectPunishDelay--;
            BotConfig currentProfile = BotConfig.forBot(bot.getName().getString());
            if (state.fallingTechLandingPending && bot.isOnGround()) {
                state.fallingTechLandingPending = false;
                if (currentProfile.fallingSprintHitTech && RANDOM.nextFloat() < 0.50f) {
                    bot.jump();
                    state.critJumpPending = true;
                }
            }
            if (state.sneakhitTicks > 0) {
                state.sneakhitTicks--;
                bot.setSneaking(true);
            } else {
                bot.setSneaking(false);
            }

            boolean smartMode = isSmart(bot);
            if (smartMode) {
                if (state.smartHardBurst && state.smartHardHitsRemaining <= 0) {
                    state.smartHardBurst = false;
                    state.smartHardNextRollTick = serverTick + 60L + RANDOM.nextInt(161);
                }
                if (!state.smartHardBurst && serverTick >= state.smartHardNextRollTick) {
                    if (RANDOM.nextFloat() < 0.28f) {
                        state.smartHardBurst = true;
                        state.smartHardHitsRemaining = 10;
                    }
                    state.smartHardNextRollTick = serverTick + 60L + RANDOM.nextInt(161);
                }
            }
            double distance = Math.sqrt(bot.squaredDistanceTo(target));
            boolean targetEatingFood = target.isUsingItem() && !target.getActiveItem().isEmpty()
                && isFoodItem(Registries.ITEM.getId(target.getActiveItem().getItem()).getPath());
            if (targetEatingFood && distance <= 4.0) {
                state.critChainActive = true;
                state.goldenAppleAggroUntil = Math.max(state.goldenAppleAggroUntil, serverTick + 20);
            }
            boolean hardBunnyhopAllowed = !combatDifficulty(bot).equals("hard")
                || distance >= 10.0
                || (target.getHealth() <= 10.0f && bot.getHealth() > target.getHealth());
            if (BotConfig.forBot(bot.getName().getString()).bunnyhopEnabled && hardBunnyhopAllowed
                && !AdvancedChaseController.isMiningChaseActive(bot, target)
                && bot.isOnGround() && !isCobwebbed(bot) && !bot.isUsingItem() && !hasExternalPriorityAction(bot)
                && (distance >= 4.5 || (distance <= 3.5 && (target.getHealth() <= 8.0f || (targetEatingFood && distance <= 4.0))))) {
                bot.jump();
                state.critJumpPending = true;
            }
            if (distance >= 5.8 && distance <= 6.2 && state.sixBlockJumpCooldownTicks <= 0
                && bot.isOnGround() && !isCobwebbed(bot) && !bot.isUsingItem() && !hasExternalPriorityAction(bot)
                && RANDOM.nextFloat() < 0.40f) {
                bot.jump(); state.sixBlockJumpPending = true; state.critJumpPending = true;
                state.sixBlockJumpCooldownTicks = 100;
            }
            if (state.sixBlockJumpPending && !bot.isOnGround() && bot.fallDistance > 0.0f) {
                state.sixBlockJumpPending = false;
            }
            // Easy and Medium sometimes make a visual-only swing at roughly 3.2 blocks;
            // The swing is deliberately outside their real attack reach, so it cannot deal damage.
            boolean fakeSwingDistance = distance >= 3.15 && distance <= 3.25;
            if (!fakeSwingDistance) {
                State existingState = STATES.get(id);
                if (existingState != null) existingState.fakeRangeSwingAttempted = false;
            } else if (combatDifficulty(bot).equals("medium")
                || combatDifficulty(bot).equals("easy")) {
                State existingState = STATES.get(id);
                if (existingState != null && !existingState.fakeRangeSwingAttempted
                    && !hasExternalPriorityAction(bot)) {
                    existingState.fakeRangeSwingAttempted = true;
                    float chance = combatDifficulty(bot).equals("medium") ? 0.45f : 0.75f;
                    if (RANDOM.nextFloat() < chance) {
                        bot.swingHand(Hand.MAIN_HAND); // visual-only miss; no attack/damage call
                    }
                }
            }
            float cooldown = bot.getAttackCooldownProgress(0.5f);
            if (smartMode && state.smartPreSwingFeintCooldown > 0) state.smartPreSwingFeintCooldown--;
            if (smartMode && target instanceof PlayerEntity attackingPlayer
                && attackingPlayer.getAttackCooldownProgress(0.5f) >= 0.85f
                && distance >= 2.2 && distance <= 5.5
                && state.smartStrafeTicks <= 0 && state.smartHitStrafeTicks <= 0
                && state.smartPreSwingFeintCooldown <= 0 && !targetEatingFood
                && !state.autoEating && RANDOM.nextFloat() < 0.38f) {
                state.preferredStrafeSign = RANDOM.nextBoolean() ? -1 : 1;
                state.smartStrafeTicks = 6;
                state.smartPreSwingFeintCooldown = 14 + RANDOM.nextInt(9);
            }
            if (cooldown < 0.90f || state.closeMissCooldown <= 0) {
                state.closeMissRolled = false;
                state.antiStrafeRolled = false;
            }
            if (state.initialRangeTicks > 0) state.initialRangeTicks--;

            boolean targetSwinging = target instanceof PlayerEntity p && p.handSwinging;
            String shieldCounterDifficulty = combatDifficulty(bot);
            float shieldCounterChance = shieldCounterDifficulty.equals("hard") ? 0.78f : shieldCounterDifficulty.equals("medium") ? 0.58f : 0.40f;
            if (state.botShielding && targetSwinging && !state.targetSwingWasActive && distance <= 4.0
                && state.shieldCounterCooldownTicks <= 0) {
                bot.clearActiveItem();
                state.botShielding = false;
                state.botShieldLockTicks = 0;
                state.shieldCounterReady = true;
                state.shieldCounterJumped = false;
                state.shieldCounterReshieldTicks = 0;
                state.shieldCounterCooldownTicks = 10;
            }
            if (state.shieldCounterJumped && !bot.isOnGround() && bot.fallDistance > 0.0f
                && !state.shieldCounterReady) {
                bot.clearActiveItem();
                state.botShielding = false;
                state.botShieldLockTicks = 0;
                state.shieldCounterReady = true;
            }
            if (targetSwinging && !state.targetSwingWasActive) {
                if (state.lastObservedTargetSwingTick >= 0) {
                    int interval = (int)Math.max(1, Math.min(40, serverTick - state.lastObservedTargetSwingTick));
                    state.observedTargetSwingInterval = state.observedTargetSwingSamples == 0
                        ? interval : (state.observedTargetSwingInterval * 3 + interval) / 4;
                    state.observedTargetSwingSamples = Math.min(20, state.observedTargetSwingSamples + 1);
                    double sampleDistance = Math.max(1.0, Math.min(4.0, distance));
                    double learningRate = shieldCounterDifficulty.equals("hard") ? 0.40 : 0.18;
                    if (Math.abs(sampleDistance - state.learnedTargetAttackDistance) > 0.45
                        && shieldCounterDifficulty.equals("hard")) learningRate = 0.65;
                    state.learnedTargetAttackDistance += (sampleDistance - state.learnedTargetAttackDistance) * learningRate;
                }
                state.lastObservedTargetSwingTick = serverTick;
                if (state.previousTargetCooldown >= 0.85f && distance <= 3.0) state.targetSwingCandidate = true;
            }
            int expectedSwingInterval = Math.max(2, state.observedTargetSwingInterval);
            long ticksSinceObservedSwing = state.lastObservedTargetSwingTick < 0 ? Long.MAX_VALUE
                : serverTick - state.lastObservedTargetSwingTick;
            boolean nearLearnedAttackDistance = Math.abs(distance - state.learnedTargetAttackDistance)
                <= (shieldCounterDifficulty.equals("hard") ? 0.65 : 0.45);
            boolean learnedAttackWindow = state.observedTargetSwingSamples >= 2 && nearLearnedAttackDistance
                && ticksSinceObservedSwing >= expectedSwingInterval - (PvpServerMode.isEnabled() ? 6 : 1)
                && ticksSinceObservedSwing <= expectedSwingInterval - (PvpServerMode.isEnabled() ? 4 : -1);
            if (learnedAttackWindow && !targetEatingFood && !isCobwebbed(bot)
                && state.adaptiveShieldTicks <= 0 && distance <= 4.0) {
                state.adaptiveShieldTicks = shieldCounterDifficulty.equals("hard") ? 8 : 14;
            }
            if (state.adaptiveShieldTicks > 0) state.adaptiveShieldTicks--;
            if (state.targetSwingCandidate && !targetSwinging) {
                state.targetSwingCandidate = false;
                if (serverTick - state.lastBotDamageTick > 2 && !state.critChainActive
                    && RANDOM.nextFloat() < 0.50f) {
                    state.critChainActive = true;
                }
            }
            state.targetSwingWasActive = targetSwinging;
            state.previousTargetCooldown = target instanceof PlayerEntity p ? p.getAttackCooldownProgress(0.5f) : 1.0f;

            // Low-health panic retreat removed: keep facing and fighting the assigned target.

            boolean botWebbed = bot.getEntityWorld().getBlockState(bot.getBlockPos()).isOf(Blocks.COBWEB);
            state.lowHealthMissActive = bot.getHealth() <= 8.0f;

            if (!state.critChainActive && serverTick >= state.nextAggroRollTick) {
                state.nextAggroRollTick = serverTick + 12 + RANDOM.nextInt(17);
                boolean specialAggro = target.getHealth() <= 8.0f || botWebbed;
                boolean randomAggroAllowed = state.hitsTaken.size() < 2 && !botWebbed;
                if (serverTick != state.lastBotDamageTick
                    && (specialAggro || (randomAggroAllowed && RANDOM.nextFloat() < 0.18f))) {
                    state.critChainActive = true;
                }
            }

            if (distance <= 3.2 && distance > 1.5 && cooldown >= 0.96f && state.openingDelay <= 0
                && !hasExternalPriorityAction(bot) && !state.closeMissRolled) {
                float missChance = missChance(bot, state);
                state.closeMissRolled = true;
                state.closeMissCooldown = 3;
                if (RANDOM.nextFloat() < missChance) {
                    state.closeAimMissTicks = 1;
                    state.closeMissYaw = (RANDOM.nextBoolean() ? 1.0f : -1.0f) * (5.0f + RANDOM.nextFloat() * 4.0f);
                    state.closeMissPitch = (RANDOM.nextBoolean() ? 1.0f : -1.0f) * (1.0f + RANDOM.nextFloat() * 2.0f);
                }
            }
            Vec3d targetVelocity = target.getVelocity();
            Vec3d toBot = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
            if (toBot.lengthSquared() > 0.0001 && cooldown >= 0.96f && distance <= 4.0
                && state.openingDelay <= 0 && !hasExternalPriorityAction(bot) && !state.antiStrafeRolled && BotConfig.forBot(bot.getName().getString()).strafingAimMiss) {
                Vec3d direction = toBot.normalize();
                Vec3d lateral = new Vec3d(-direction.z, 0.0, direction.x);
                if (Math.abs(targetVelocity.dotProduct(lateral)) > 0.075) {
                    state.antiStrafeRolled = true;
                }
                // Removed the extra random aim-disable roll; it stacked with ordinary misses.
            }
            aimAt(bot, target, state, distance);
            boolean visible = hasClearAttackLine(bot, target) || trappedTarget;
            boolean facing = trappedTarget || isFacingTarget(bot, target, 16.0f);
            if (trappedTarget) {
                state.critChainActive = true;
                state.openingDelay = 0;
                state.critJumpPending = false;
            }
            boolean priorityAction = hasExternalPriorityAction(bot);


            if ((combatDifficulty(bot).equals("hard") || smartMode) && state.firstEncounter
                && hasAxeInHands(target)) {
                state.targetAxeHoldTicks++;
            } else {
                state.targetAxeHoldTicks = 0;
            }
            if ((combatDifficulty(bot).equals("hard") || smartMode) && state.firstEncounter
                && hasItem(bot, "_axe")
                && (smartMode ? (distance >= 5.0 || state.targetAxeHoldTicks >= 4)
                    : (distance >= 5.0 || (distance >= 4.0 && state.targetAxeHoldTicks > 5)))) {
                state.firstEncounterAxeActive = true;
                state.firstEncounterAxeUsed = true;
                state.firstEncounterAxeHits = 0;
                state.firstEncounterAxeHitsRequired = smartMode ? 1 : 1 + RANDOM.nextInt(2);
                state.firstEncounter = false;
                state.encounterActive = true;
                state.encounterTick = serverTick;
                state.lastCombatTick = serverTick;
                state.initialRangeTicks = 20;
                state.critChainActive = true;
            }
            updateEncounter(bot, target, state, distance);
            boolean nethSmpKit = isNethSmpKit(bot);
            boolean diamondSmpKit = isDiamondSmpKit(bot);
            updateMovement(bot, target, state, distance);
            if (smartMode) dodgeSmartCobwebs(bot, target, state);
            else dodgeNearbyCobweb(bot, state);
            if (smartMode) {
                if (state.smartShieldCooldown > 0) state.smartShieldCooldown--;
                if (state.smartAnnoyingTicks > 0) state.smartAnnoyingTicks--;
                if (state.smartLongSpinTicks > 0) state.smartLongSpinTicks--;
                if (state.smartLockInTicks > 0) state.smartLockInTicks--;
                if (state.smartArmorBreakTicks > 0) state.smartArmorBreakTicks--;
                int armorPieces = countEquippedArmorPieces(target);
                if (state.smartTargetArmorPieces >= 0 && armorPieces < state.smartTargetArmorPieces) {
                    state.smartArmorBreakTicks = 60;
                    state.windChargeAttackPending = true;
                    state.smartBackTicks = Math.max(state.smartBackTicks, 8);
                }
                state.smartTargetArmorPieces = armorPieces;
            }
            if (isPressurePlateWebbed(target)) applyPressureTrapStance(bot, target, state);
            else {
                state.pressureTrapStrafeTicks = 0;
                if (state.pressureTrapSneaking) {
                    bot.setSneaking(false);
                    state.pressureTrapSneaking = false;
                }
            }
            equipCombatWeapon(bot, target, state);
            if (smartMode && (state.smartAnnoyingTicks > 0 || state.smartSpinAxePending)) equipBestAxe(bot);
            updateShielding(bot, target, state, distance, BotConfig.forBot(bot.getName().getString()));
            // A trapped opponent is a damage opportunity, not a utility/shielding window.
            // Clear any active use and force a real sword after all defensive item logic.
            if (trappedTarget) {
                // Keep emergency eating available while the opponent is webbed.
                // Otherwise the bot still commits to the trapped-target punish.
                boolean emergencyWebFood = (isCobwebbed(target) || isCobwebbed(bot))
                    && ((bot.getHungerManager().getFoodLevel() < 20 && bot.getHealth() <= 12.0f)
                        || (bot.getHealth() <= 14.0f && hasGoldenAppleInInventory(bot)))
                    && hasFoodInInventory(bot);
                boolean activeFood = bot.isUsingItem() && !bot.getActiveItem().isEmpty()
                    && isFoodItem(Registries.ITEM.getId(bot.getActiveItem().getItem()).getPath());
                if (bot.isUsingItem() && !activeFood) bot.clearActiveItem();
                if (!emergencyWebFood && !activeFood) {
                    state.autoEating = false;
                    state.autoEatWasUsing = false;
                    state.autoEatUsesRemaining = 0;
                    equipBestSword(bot);
                }
                state.botShielding = false;
                state.critChainActive = !emergencyWebFood && !activeFood;
                state.openingDelay = 0;
            }
            if (isStandingOnPressurePlate(target) && state.autoEating) {
                if (bot.isUsingItem()) bot.clearActiveItem();
                restoreAutoEatSelection(bot, state);
                state.autoEating = false;
                state.autoEatWasUsing = false;
                state.autoEatUsesRemaining = 0;
            }
            boolean universalFoodEmergency = bot.getHungerManager().getFoodLevel() < 20
                && bot.getHealth() <= 12.0f && hasFoodInInventory(bot);
            if (!universalFoodEmergency && !trappedTarget
                && updateAutoPotions(bot, state, target, distance, currentProfile)) continue;
            boolean crowdedOpponents = countNearbyOpponents(bot, 5.0) >= 2;
            boolean targetCurrentlyEatingFood = target.isUsingItem() && !target.getActiveItem().isEmpty()
                && isFoodItem(Registries.ITEM.getId(target.getActiveItem().getItem()).getPath());
            boolean foodPriority = (bot.getHungerManager().getFoodLevel() < 20
                && (bot.getHealth() <= 8.0f
                    || distance >= 8.0
                    || targetCurrentlyEatingFood
                    || (state.armorDisadvantageMode && serverTick >= state.nextArmorEatTick
                        && state.hitsTaken.size() - state.armorEatHitBaseline >= state.armorEatHitThreshold)))
                || (bot.getHealth() <= 8.0f && hasGoldenAppleInInventory(bot));
            // When food is needed at close range, give the existing opponent-web
            // controller one chance to create space before starting the meal.
            if (!trappedTarget && !state.autoEating && !isStandingOnPressurePlate(target)
                && ((foodPriority && distance <= 3.5 && hasCobwebItem(bot))
                    || (!foodPriority && crowdedOpponents))
                && CobwebController.tick(bot, target, combatDifficulty(bot), serverTick)) continue;
            boolean emergencyWebFood = trappedTarget && (isCobwebbed(target) || isCobwebbed(bot))
                && ((bot.getHungerManager().getFoodLevel() < 20 && bot.getHealth() <= 12.0f)
                    || (bot.getHealth() <= 14.0f && hasGoldenAppleInInventory(bot)))
                && hasFoodInInventory(bot);
            // Do not abort a committed wind-charge/mace fall merely because the
            // bot is hungry or has reached ordinary food range. Let the combo land;
            // only a genuinely critical health state may interrupt it.
            boolean criticalFoodInterrupt = bot.getHealth() <= 4.0f
                || (bot.getHungerManager().getFoodLevel() <= 3 && bot.getHealth() <= 8.0f);
            boolean maceComboActive = MaceController.isComboActive(bot);
            if (criticalFoodInterrupt && maceComboActive) {
                MaceController.cancel(bot, server);
                maceComboActive = false;
            }
            if ((!trappedTarget || emergencyWebFood || foodPriority)
                && (!maceComboActive || criticalFoodInterrupt)
                && (!bot.getMainHandStack().isOf(Items.MACE) || criticalFoodInterrupt)
                && !isStandingOnPressurePlate(target)) {
                updateAutoEat(bot, state, target, distance);
            }
            if (!trappedTarget && !foodPriority && !state.autoEating && !isStandingOnPressurePlate(target)
                && CobwebController.tick(bot, target, combatDifficulty(bot), serverTick)) continue;
            // Ranged bow utility runs only after the universal eating decision. It must
            // never pre-empt a survival eat, mace cancellation, or active food use.
            if (!foodPriority && !state.autoEating && !bot.isUsingItem()
                && !trappedTarget && TrappedTargetBowController.tick(bot, target)) continue;

            if (state.uppercutDelay > 0) state.uppercutDelay--;
            if (state.groundHitPause > 0) state.groundHitPause--;

            String difficulty = combatDifficulty(bot);
            BotConfig botConfig = BotConfig.forBot(bot.getName().getString());
            double attackRange = botConfig.swordAutoAttackRange;
            boolean dogpilePressure = countBotsTargeting(target) >= 2;
            if (dogpilePressure && !difficulty.equals("hard")) {
                // A jumper deliberately fights at short vanilla-like reach while
                // teammates are already piling onto the same opponent.
                attackRange = 2.4;
            } else if (state.firstEncounterAxeActive) {
                attackRange = 2.6;
            } else if (difficulty.equals("medium")) {
                // Medium gets shorter reach only while its total remaining armor durability is higher.
                // A cobwebbed opponent is always attacked at the normal 2.8-block reach.
                attackRange = mediumDurabilityAdvantage && !isCobwebbed(target) ? 2.4 : 2.8;
            } else if (!state.hitsTaken.isEmpty() && difficulty.equals("hard")) {
                attackRange = 2.8;
            } else if (state.initialRangeTicks > 0 && (difficulty.equals("medium") || difficulty.equals("hard"))) {
                attackRange = 2.4;
            }
            Vec3d towardOpponent = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
            Vec3d horizontalVelocity = new Vec3d(bot.getVelocity().x, 0.0, bot.getVelocity().z);
            boolean movingForwardAtCloseRange = distance <= 3.2
                && towardOpponent.lengthSquared() > 0.0001
                && horizontalVelocity.dotProduct(towardOpponent.normalize()) > 0.015;
            if (movingForwardAtCloseRange && !state.forwardReachCondition) {
                state.forwardShortReach = RANDOM.nextFloat() < 0.50f;
            } else if (!movingForwardAtCloseRange) {
                state.forwardShortReach = false;
            }
            state.forwardReachCondition = movingForwardAtCloseRange;
            if (state.forwardReachCondition && state.forwardShortReach && !difficulty.equals("medium")) {
                attackRange = 2.2;
            }
            boolean pCritEnabled = botConfig.pCrit;
            if (pCritEnabled && state.pCritWasAirborne && bot.isOnGround()) {
                state.pCritWasAirborne = false;
                state.pCritJumpStarted = false;
                state.pCritGate = false;
            }

            boolean safeForJumpCrit = !bot.isTouchingWater() && !bot.isClimbing()
                && !bot.hasVehicle() && !bot.hasStatusEffect(StatusEffects.BLINDNESS)
                && !bot.getEntityWorld().getBlockState(bot.getBlockPos()).isOf(Blocks.COBWEB);
            boolean inCritSpacing = distance >= 1.85 && distance <= Math.min(attackRange, 2.90);
            float critCommitChance = switch (difficulty) {
                case "hard" -> 0.95f;
                case "medium" -> 0.78f;
                case "normal" -> 0.58f;
                default -> 0.42f;
            };
            boolean diamondAllowsCrit = !diamondSmpKit || (state.successfulHitsInCombo % 3 == 0 && RANDOM.nextFloat() < 0.35f);
            boolean smartCritAllowed = !smartMode || state.smartHardBurst || targetEatingFood || target.getHealth() <= 12.0f;
            boolean shouldStartCrit = !nethSmpKit && diamondAllowsCrit && smartCritAllowed
                && (state.firstEncounterAxeActive || state.critChainActive || (smartMode && state.smartHardBurst)) && safeForJumpCrit
                && inCritSpacing && bot.isOnGround() && !state.critJumpPending;

            if (botConfig.uppercut && state.uppercutReady && bot.isOnGround() && !state.critJumpPending) {
                bot.jump();
                state.critJumpPending = true;
                state.uppercutAwaitingNextHit = true;
                state.uppercutInterrupted = false;
                state.uppercutReady = false;
                state.uppercutHitsCount = 0;
                state.uppercutHitsRequired = botConfig.uppercutMinHits
                    + RANDOM.nextInt(Math.max(1, botConfig.uppercutMaxHits - botConfig.uppercutMinHits + 1));
            } else if (shouldStartCrit) {
                // Keep sprint through takeoff; release it only during the falling attack window.
                bot.jump();
                state.critJumpPending = true;
                state.critSprintReleaseTicks = 1;
            }

            boolean fallingAttackWindow = !bot.isOnGround() && bot.fallDistance > 0.0f
                && cooldown >= 0.85f && distance <= attackRange && visible && facing
                && !priorityAction && state.openingDelay <= 0;
            if (fallingAttackWindow && bot.isSprinting()) {
                if (state.critChainActive) {
                    bot.setSprinting(false);
                } else if (botConfig.fallingSprintHitTech && RANDOM.nextFloat() < 0.15f) {
                    state.fallingSprintTechAttack = true;
                } else if (!state.fallingSprintTechAttack) {
                    bot.setSprinting(false);
                }
            }
            boolean fallingCrit = state.critJumpPending
                && bot.fallDistance > 0.0f && !bot.isOnGround()
                && !bot.isClimbing() && !bot.isTouchingWater()
                && !bot.hasStatusEffect(StatusEffects.BLINDNESS)
                && !bot.hasVehicle() && !bot.isSprinting();
            if (state.critSprintReleaseTicks > 0) state.critSprintReleaseTicks--;

            boolean pCritFalling = nethSmpKit || (state.firstEncounterAxeActive
                ? (!bot.isOnGround() && bot.getVelocity().y < -0.05)
                : (!pCritEnabled || !state.pCritGate || (!bot.isOnGround() && bot.getVelocity().y < -0.05)));
            boolean hitSelectReleased = true;
            boolean urgentShieldFollowup = state.axeBreakReady || state.unshieldPunishReady || state.shieldStunReady || state.shieldCounterReady;
            boolean normalAttackAllowed = BotConfig.forBot(bot.getName().getString()).swordAutoAttackEnabled
                && state.attackDisabledTicks <= 0 && !priorityAction && hitSelectReleased && state.hitSelectPunishDelay <= 0
                && state.openingDelay <= 0
                && ((nethSmpKit || (diamondSmpKit && target.getHealth() <= 8.0f))
                    ? (target.getHealth() <= 8.0f || pCritFalling || serverTick - state.lastBotDamageTick >= 3)
                    : (state.axeBreakReady || state.shieldCounterReady || (state.firstEncounterAxeActive ? pCritFalling : (pCritFalling || serverTick - state.lastBotDamageTick >= 8))))
                && cooldown >= 0.90f && state.shieldStunDelay <= 0
                && (!state.shieldCounterJumped || state.shieldCounterReady);
            boolean urgentFacing = urgentShieldFollowup && isFacingTarget(bot, target, 35.0f);
            boolean targetCurrentlyShielding = target.isBlocking()
                || (target.isUsingItem() && !target.getActiveItem().isEmpty()
                    && target.getActiveItem().isOf(Items.SHIELD));
            // Never let ordinary sword auto-attack waste hits on an active shield.
            // Shield hits are permitted only when the axe-break / counter state explicitly authorizes them.
            boolean shieldBreakAttackAuthorized = state.axeBreakReady || state.shieldCounterReady || state.unshieldPunishReady;
            String heldWeaponPath = Registries.ITEM.getId(bot.getMainHandStack().getItem()).getPath();
            boolean shieldBreakWeaponReady = heldWeaponPath.endsWith("_axe") || heldWeaponPath.equals("mace");
            boolean mayAttack = (normalAttackAllowed || urgentShieldFollowup)
                && (!targetCurrentlyShielding || (shieldBreakAttackAuthorized && shieldBreakWeaponReady))
                && !priorityAction && distance <= (urgentShieldFollowup ? 3.0 : attackRange)
                && visible && hasClearAttackLine(bot, target) && (urgentFacing || facing) && !state.botShielding && !bot.isUsingItem()
                && !isCobwebBlockingAttack(bot, target, distance)
                && (urgentShieldFollowup || state.baitTicks <= 0 || distance <= 1.65);

            if (mayAttack) {
                boolean closeSwordMiss = !urgentShieldFollowup && distance <= 1.5 && !bot.getMainHandStack().isEmpty()
                    && Registries.ITEM.getId(bot.getMainHandStack().getItem()).getPath().endsWith("_sword") && RANDOM.nextFloat() < 0.25f;
                if (closeSwordMiss) {
                    bot.swingHand(Hand.MAIN_HAND);
                } else if (state.comboWhiff > 0 && !urgentShieldFollowup) {
                    state.comboWhiff--;
                    bot.swingHand(Hand.MAIN_HAND); // deliberate visual whiff: swing without applying damage
                } else {
                    // Grounded attacks keep sprint for sprint-hit knockback.
                    // Only falling attacks in the ready window release sprint for crits.
                    boolean sprintAtAttack = bot.isSprinting();
                    if (!bot.isOnGround() && bot.fallDistance > 0.0f && cooldown >= 0.85f && !state.fallingSprintTechAttack) {
                        bot.setSprinting(false);
                    }
                    if (state.sneakNextAttack) bot.setSneaking(true);
                    state.lastAttackWasSprint = sprintAtAttack;
                    state.wasSprintFallingAttack = !bot.isOnGround() && bot.fallDistance > 0.0f && sprintAtAttack;
                    state.fallingSprintTechAttack = false;
                    if (target.isBlocking() && distance <= 3.0
                        && combatDifficulty(bot).equals("hard")) {
                        state.shieldPressureHits++;
                    }
                    float targetHealthBeforeAttack = target.getHealth();
                    boolean underwaterMiss = bot.isTouchingWater()
                        && target.isTouchingWater() && target.isSwimming()
                        && RANDOM.nextFloat() < 0.30f;
                    if (!underwaterMiss) bot.attack(target);
                    bot.swingHand(Hand.MAIN_HAND);
                    if (state.firstEncounterAxeActive && target.getHealth() < targetHealthBeforeAttack) {
                        state.firstEncounterAxeHits++;
                        if (state.firstEncounterAxeHits >= state.firstEncounterAxeHitsRequired) {
                            state.firstEncounterAxeActive = false;
                            state.critChainActive = false;
                            equipBestSword(bot);
                        }
                    }
                    if (fallingCrit && target.getHealth() < targetHealthBeforeAttack) state.critChainActive = true;
                    state.postAttackShieldTicks = 3;
                    if (state.shieldCounterReady) {
                        state.shieldCounterReady = false;
                        state.shieldCounterJumped = false;
                        state.shieldCounterReshieldTicks = 2 + RANDOM.nextInt(4);
                        state.botShielding = false;
                    }
                    if (smartMode && target.getHealth() < targetHealthBeforeAttack) {
                        if (state.smartSpinAxePending) {
                            state.smartSpinAxePending = false;
                            equipBestSword(bot);
                        }
                        state.smartLastHitTick = serverTick;
                        state.smartLastHitDistance = distance;
                        state.smartEncounterHits++;
                        state.smartHitsSinceShield++;
                        state.smartStrafeTicks = 0;
                        state.smartHitStrafeTicks = 4;
                        if (state.smartAnnoyingTicks > 0) {
                            state.smartAnnoyingHits++;
                            if (state.smartAnnoyingHits >= state.smartAnnoyingHitsRequired) {
                                state.smartAnnoyingTicks = 0;
                                state.smartAnnoyingHits = 0;
                                equipBestSword(bot);
                            }
                        }
                        state.smartShieldHitsRequired = 1 + RANDOM.nextInt(2);
                        if (target.getHealth() <= 12.0f || targetEatingFood) state.smartLockInTicks = 30;
                        if (bot.getHealth() <= 8.0f || bot.getHealth() <= target.getHealth() - 2.0f) {
                            state.smartPostHitRetreatTicks = 20;
                            state.windChargeAttackPending = true;
                            state.smartOffensiveDisengage = bot.getHealth() <= 4.0f
                                || bot.getHealth() < target.getHealth();
                            state.smartForceWindHealEat = !state.smartOffensiveDisengage;
                        }
                        if (state.smartArmorBreakTicks > 0) state.smartArmorBreakTicks = 0;
                    }
                    if (target.getHealth() < targetHealthBeforeAttack && state.backstabPositioned) {
                        state.backstabHits++;
                        boolean targetAllowsContinuousBackstab = target.getHealth() <= 8.0f || targetEatingFood;
                        if (!targetAllowsContinuousBackstab && state.backstabHits >= state.backstabStopAfterHits) {
                            state.backstabPositioned = false;
                            state.positioningForBackstab = false;
                            state.repositionSequence = false;
                        }
                    }
                    if (state.axeBreakReady) {
                        state.backstabPositioned = false;
                        state.positioningForBackstab = false;
                        state.repositionSequence = false;
                        state.axeBreakReady = false;
                        state.axeBreakReadyTicks = 0;
                        state.axeBreakDelay = -1;
                        state.shieldBreakWaitTicks = -1;
                        state.shieldBreakCooldownTicks = 100;
                        state.targetShieldDisabledTicks = 100;
                        state.enemyShieldHoldTicks = 0;
                        state.successfulHitsInCombo = 0;
                        String shieldDifficulty = combatDifficulty(bot);
                        boolean stunRoll = botConfig.stunEnabled
                            && (shieldDifficulty.equals("hard")
                                || (shieldDifficulty.equals("medium") && RANDOM.nextFloat() < 0.50f));
                        if (stunRoll) {
                            state.shieldStunDelay = 2;
                            state.shieldStunReady = false;
                        }
                        equipBestSword(bot);
                    }
                    if (state.unshieldPunishReady) state.unshieldPunishReady = false;
                    if (state.shieldStunReady) state.shieldStunReady = false;
                    state.sneakNextAttack = false;
                    state.critJumpPending = false;
                    state.critSprintReleaseTicks = 0;
                    state.hitSelectCounterHit = false;
                    if (state.pCritGate) {
                        state.pCritGate = false;
                        state.pCritWasAirborne = false;
                    }
                    state.openingDelay = 0;
                }
            }

            if (state.openingDelay > 0) state.openingDelay--;
            // Tick BlockChase every server tick while it is active so normal
            // combat movement cannot interrupt its jump/place rhythm.
            if (!AdvancedChaseController.isMiningChaseActive(bot, target)
                && BlockChaseController.tick(bot, target)) continue;
        }
    }

    private static boolean tickBoosting(ServerPlayerEntity bot, LivingEntity target) {
        BoostAssignment active = ACTIVE_BOOSTS.get(bot.getUuid());
        if (active != null) {
            Entity boostedEntity = bot.getEntityWorld().getEntity(active.boostedBot());
            boolean validActiveBoost = target != null && target.isAlive()
                && target.getUuid().equals(active.opponent())
                && boostedEntity instanceof ServerPlayerEntity boosted
                && boosted.isAlive() && isFriendly(bot, boosted);
            if (!validActiveBoost) {
                ACTIVE_BOOSTS.remove(bot.getUuid());
            } else {
                ServerPlayerEntity boosted = (ServerPlayerEntity) boostedEntity;
                double boostedDistance = Math.sqrt(boosted.squaredDistanceTo(target));
                double helperDistance = Math.sqrt(bot.squaredDistanceTo(target));
                if (boostedDistance <= 4.0 && helperDistance <= 4.0) {
                    ACTIVE_BOOSTS.remove(bot.getUuid());
                    return false;
                }
                return BoostingController.tick(bot, boosted, target);
            }
        }

        if (target == null || !target.isAlive()) return false;
        long lastRecalculation = BOOST_RECALC_TICKS.getOrDefault(bot.getUuid(), Long.MIN_VALUE / 2);
        if (serverTick - lastRecalculation < 8L) return false;
        BOOST_RECALC_TICKS.put(bot.getUuid(), serverTick);

        java.util.List<ServerPlayerEntity> teammatesOnTarget = new java.util.ArrayList<>();
        for (ServerPlayerEntity candidate : BotManager.all()) {
            if (candidate == null || !candidate.isAlive() || !isFriendly(bot, candidate)) continue;
            String candidateId = key(candidate.getName().getString());
            State candidateState = STATES.get(candidateId);
            UUID cachedTarget = TARGET_CACHE.get(candidateId);
            boolean targetingSameOpponent = target.getUuid().equals(cachedTarget)
                || (candidateState != null && target.getUuid().equals(candidateState.target));
            if (targetingSameOpponent) teammatesOnTarget.add(candidate);
        }

        if (teammatesOnTarget.size() < 2) return false;

        ServerPlayerEntity boosted = teammatesOnTarget.stream()
            .min(java.util.Comparator.comparingDouble(candidate -> candidate.squaredDistanceTo(target)))
            .orElse(null);
        if (boosted == null || Math.sqrt(boosted.squaredDistanceTo(target)) < 3.6) return false;

        ServerPlayerEntity helper = teammatesOnTarget.stream()
            .filter(candidate -> candidate != boosted)
            .min(java.util.Comparator.comparingDouble(candidate -> candidate.squaredDistanceTo(boosted)))
            .orElse(null);

        if (helper != bot) return false;

        double boostedDistance = Math.sqrt(boosted.squaredDistanceTo(target));
        double helperDistance = Math.sqrt(helper.squaredDistanceTo(target));
        if (boostedDistance <= 4.0 && helperDistance <= 4.0) return false;

        ACTIVE_BOOSTS.put(bot.getUuid(), new BoostAssignment(boosted.getUuid(), target.getUuid()));
        return BoostingController.tick(helper, boosted, target);
    }

    private static int countBotsTargeting(LivingEntity target) {
        int count = 0;
        for (ServerPlayerEntity candidate : BotManager.all()) {
            if (candidate == null || !candidate.isAlive()) continue;
            State candidateState = STATES.get(key(candidate.getName().getString()));
            if (candidateState != null && target.getUuid().equals(candidateState.target)) count++;
        }
        return count;
    }

    /** Stable left/right assignment for every bot currently committed to this target. */
    private static int flankSignFor(ServerPlayerEntity bot, LivingEntity target) {
        java.util.List<ServerPlayerEntity> focused = BotManager.all().stream()
            .filter(candidate -> candidate != null && candidate.isAlive())
            .filter(candidate -> {
                State candidateState = STATES.get(key(candidate.getName().getString()));
                return candidateState != null && target.getUuid().equals(candidateState.target);
            })
            .sorted(java.util.Comparator.comparing(candidate -> candidate.getUuid().toString()))
            .toList();
        if (focused.size() < 2) return 0;
        int index = -1;
        for (int i = 0; i < focused.size(); i++) {
            if (focused.get(i).getUuid().equals(bot.getUuid())) { index = i; break; }
        }
        if (index < 0) return 0;
        return index % 2 == 0 ? -1 : 1;
    }

    private static void updateShielding(ServerPlayerEntity bot, LivingEntity target, State state, double distance, BotConfig config) {
        if (isSmart(bot)) {
            updateSmartShielding(bot, target, state, distance, config);
            return;
        }
        if (!config.shieldingEnabled) {
            if (state.botShielding) bot.clearActiveItem();
            state.botShielding = false;
            state.axeBreakReady = false;
            state.shieldCounterReady = false;
            return;
        }

        ItemStack offhand = bot.getOffHandStack();
        boolean hasShield = hasItem(bot, "shield");
        boolean hasTotem = hasItem(bot, "totem_of_undying");
        boolean nearbyWeaponThreat = false;
        for (Entity entity : bot.getEntityWorld().getOtherEntities(bot, bot.getBoundingBox().expand(5.0))) {
            if (entity instanceof LivingEntity living && living.isAlive() && hasAxeOrMace(living)) {
                nearbyWeaponThreat = true;
                break;
            }
        }
        boolean targetThreat = hasAxeOrMace(target);
        boolean totemPreferred = hasTotem && bot.getHealth() <= 6.0f
            && !EmergencyTotemController.hasPopped(bot);
        String offhandId = offhand.isEmpty() ? "" : Registries.ITEM.getId(offhand.getItem()).getPath();
        if (totemPreferred) {
            if (!offhandId.equals("totem_of_undying")) equipOffhandFromInventory(bot, "totem_of_undying");
        } else if (hasShield && !offhandId.equals("shield")) {
            equipOffhandFromInventory(bot, "shield");
        } else if (!hasShield && hasTotem && !offhandId.equals("totem_of_undying")) {
            equipOffhandFromInventory(bot, "totem_of_undying");
        }

        offhand = bot.getOffHandStack();
        boolean shieldEquipped = !offhand.isEmpty()
            && Registries.ITEM.getId(offhand.getItem()).getPath().equals("shield");
        boolean shieldCoolingDown = bot.getItemCooldownManager().isCoolingDown(Items.SHIELD.getDefaultStack());
        boolean skipShieldOpening = state.skipOpeningShield && state.encounterActive
            && serverTick - state.encounterTick < 20;
        String mainHandId = bot.getMainHandStack().isEmpty() ? "" : Registries.ITEM.getId(bot.getMainHandStack().getItem()).getPath();
        boolean holdingCombatWeapon = mainHandId.endsWith("_sword") || mainHandId.endsWith("_axe");
        boolean enemyShielding = target.isBlocking() || (target.isUsingItem()
            && !target.getActiveItem().isEmpty()
            && Registries.ITEM.getId(target.getActiveItem().getItem()).getPath().equals("shield"));
        boolean enemyEating = (target.isUsingItem() && !target.getActiveItem().isEmpty()
            && isFoodItem(Registries.ITEM.getId(target.getActiveItem().getItem()).getPath()))
            || isFoodItem(Registries.ITEM.getId(target.getMainHandStack().getItem()).getPath())
            || isFoodItem(Registries.ITEM.getId(target.getOffHandStack().getItem()).getPath());
        // Use the full feet/body/eye test: a web at head height must trigger the same
        // immediate shield-break response as a web at the target's feet.
        boolean targetInCobweb = isCobwebbed(target);
        String difficulty = combatDifficulty(bot);
        boolean dogpilePressure = countBotsTargeting(target) >= 2;
        boolean dogpileElite = difficulty.equals("hard") || difficulty.equals("nn") || difficulty.equals("smart");
        boolean justFinishedEating = state.targetWasEating && !enemyEating;
        state.targetWasEating = enemyEating;

        if (enemyShielding) {
            state.enemyShieldHoldTicks++;
            if (!dogpilePressure) state.dogpileShieldBreakRolled = false;
            // In a dogpile, ordinary jumpers only commit to an axe/shield break
            // 25% of the time. Roll once per shield-hold, not every tick.
            if (dogpilePressure && !dogpileElite && !state.dogpileShieldBreakRolled) {
                state.dogpileShieldBreakRolled = true;
                if (RANDOM.nextFloat() < 0.75f) return;
            }
            // A shielded opponent trapped in cobweb is a guaranteed axe-break opportunity.
            // Hard, NN and Medium skip the usual wait/flank randomness and break immediately.
            if (targetInCobweb && hasItem(bot, "_axe") && distance <= 4.0
                && (difficulty.equals("hard") || difficulty.equals("nn") || difficulty.equals("medium"))
                && state.targetShieldDisabledTicks <= 0 && !state.axeBreakReady) {
                if (state.botShielding || bot.isUsingItem()) bot.clearActiveItem();
                state.botShielding = false;
                state.botShieldLockTicks = 0;
                state.axeBreakReady = true;
                state.axeBreakReadyTicks = 20;
                state.axeBreakDelay = -1;
                state.shieldBreakWaitTicks = -1;
                state.shieldBreakPlan = -1;
                state.backstabPositioned = false;
                state.positioningForBackstab = false;
                equipBestAxe(bot);
            }
        } else {
            state.dogpileShieldBreakRolled = false;
            boolean hadHeldShield = state.enemyShieldHoldTicks >= 1;
            if (state.shieldBreakWaitTicks >= 0 && distance <= 3.0) {
                state.unshieldPunishReady = true;
                state.shieldBreakWaitTicks = -1;
            } else if (hadHeldShield && distance <= 3.0 && state.targetShieldDisabledTicks <= 0) {
                state.unshieldPunishReady = true;
            }
            state.enemyShieldHoldTicks = 0;
            state.axeBreakDelay = -1;
            state.shieldBreakPlan = -1;
            state.axeBreakReady = false;
        }

        boolean enemyHasShield = enemyShielding && state.targetShieldDisabledTicks <= 0;
        boolean axeAvailable = hasItem(bot, "_axe");
        // Backstab is occasional; most shield holds get a direct axe break.
        // If the flank route stalls, the timeout falls back to the same break.
        boolean canBreak = enemyShielding && axeAvailable && distance <= 3.2
            && state.backstabPositioned;
        if (enemyShielding && axeAvailable && distance <= 4.0
            && state.enemyShieldHoldTicks >= (difficulty.equals("hard") ? 1 : 2)
            && !state.positioningForBackstab && !state.backstabPositioned && !state.axeBreakReady) {
            // Hard bots commit to axe breaks much more often instead of repeatedly
            // swinging a sword into the shield. Occasional flanks remain possible.
            float flankChance = difficulty.equals("hard") ? 0.08f : 0.18f;
            if (RANDOM.nextFloat() < flankChance) {
                state.positioningForBackstab = true;
                state.positioningForSideHit = false;
                state.positioningTicks = 0;
                state.repositionSequence = true;
                state.movementMode = 0;
                state.movementTicks = 0;
            } else {
                state.backstabPositioned = true;
            }
        }

        if (!enemyShielding) {
            if (state.enemyShieldHoldTicks >= 3 && distance <= 3.0 && state.targetShieldDisabledTicks <= 0)
                state.unshieldPunishReady = true;
            state.enemyShieldHoldTicks = 0;
            state.axeBreakDelay = -1;
            state.shieldBreakPlan = -1;
            state.axeBreakReady = false;
            state.shieldBreakWaitTicks = -1;
        } else if (canBreak && !state.axeBreakReady) {
            // Immediate, deterministic shield break: this locked target only, within 3 blocks.
            if (state.botShielding || bot.isUsingItem()) bot.clearActiveItem();
            state.botShielding = false;
            state.botShieldLockTicks = 0;
            state.axeBreakReady = true;
            state.axeBreakReadyTicks = 20;
            state.axeBreakDelay = -1;
            state.shieldBreakWaitTicks = -1;
            state.shieldBreakPlan = -1;
            equipBestAxe(bot);
        }

        boolean firstEncounter = state.encounterActive && serverTick - state.encounterTick <= 20 && !state.firstShieldJumpDone;
        boolean firstEncounterShield = config.firstEncounterShielding && firstEncounter
            && shieldEquipped && distance <= 3.6 && distance >= 2.8;
        if (firstEncounterShield && bot.isOnGround() && !state.firstShieldJumpStarted) {
            bot.jump();
            state.firstShieldJumpStarted = true;
        }
        if (firstEncounterShield && state.firstShieldJumpStarted && !bot.isOnGround()) state.firstShieldJumpDone = true;

        boolean enemyFalling = !target.isOnGround() && target.getVelocity().y < -0.05;
        boolean tookRecentHit = serverTick - state.lastBotDamageTick <= 3;
        boolean recoveryShield = bot.getAttackCooldownProgress(0.5f) < 0.7f;
        boolean comboPressure = state.successfulHitsInCombo >= 2;
        boolean hard = difficulty.equals("hard");
        boolean hardWait = hard && state.shieldBreakWaitTicks >= 0 && enemyShielding;
        boolean hardShieldTrap = hard && distance <= 4.0
            && state.shieldPressureHits >= state.nextShieldTrapHit;
        boolean hardRandomShield = hard && distance <= 4.0 && !enemyEating && !targetInCobweb
            && !comboPressure && RANDOM.nextFloat() < 0.025f;
        boolean adaptiveShield = state.adaptiveShieldTicks > 0 && distance <= 4.0;
        boolean shieldDurationExpired = state.botShielding && state.botShieldTicks >= state.botShieldMaxTicks;
        if (shieldDurationExpired) state.botShieldCooldownTicks = 8 + RANDOM.nextInt(13);
        boolean fallingCritRelease = !bot.isOnGround() && bot.fallDistance > 0.0f;
        boolean postAttackShield = state.postAttackShieldTicks > 0;
        boolean shouldShield = config.shieldingEnabled && shieldEquipped && holdingCombatWeapon && !totemPreferred
            && !shieldCoolingDown && !skipShieldOpening && !state.autoEating
            && state.botShieldDisabledTicks <= 0 && state.botShieldCooldownTicks <= 0
            && !shieldDurationExpired && !enemyEating && !targetInCobweb && !comboPressure
            && !fallingCritRelease && distance <= 4.0;
        if (!hard && adaptiveShield && shieldEquipped && !shieldCoolingDown && !skipShieldOpening
            && state.botShieldDisabledTicks <= 0 && !enemyEating && !targetInCobweb
            && !comboPressure && !state.autoEating && state.botShieldCooldownTicks <= 0) shouldShield = true;
        if (hard) {
            shouldShield = config.shieldingEnabled && shieldEquipped && holdingCombatWeapon
                && !shieldCoolingDown && !skipShieldOpening
                && !state.autoEating && state.botShieldDisabledTicks <= 0
                && state.botShieldCooldownTicks <= 0 && !shieldDurationExpired
                && !enemyEating && !targetInCobweb && !comboPressure && !fallingCritRelease && distance <= 4.0
                && (postAttackShield || hardWait || hardShieldTrap || hardRandomShield || adaptiveShield || state.botShielding);
        }

        if (hard && !shieldCoolingDown && !skipShieldOpening
            && state.botShieldDisabledTicks <= 0 && !enemyEating && !targetInCobweb && !comboPressure && !state.botShielding
            && distance <= 4.0 && !enemyShielding && state.shieldCounterCooldownTicks <= 0
            && RANDOM.nextFloat() < 0.025f) {
            shouldShield = true;
        }
        if (distance > 4.0 || fallingCritRelease || (dogpilePressure && !dogpileElite)) shouldShield = false;
        if (comboPressure || enemyEating || targetInCobweb || state.autoEating || state.shieldCounterReady) shouldShield = false;
        if (state.axeBreakReady || state.unshieldPunishReady) shouldShield = false;
        if (state.botShielding && (state.axeBreakReady || state.unshieldPunishReady || state.shieldCounterReady)) {
            bot.clearActiveItem();
            state.botShielding = false;
            state.botShieldLockTicks = 0;
        }

        // During a Hard wait-for-unshield plan, remain defensive but keep movement active.
        if (hardWait && shieldEquipped && !shieldCoolingDown && !skipShieldOpening
            && !enemyEating && !targetInCobweb && !comboPressure
            && !state.autoEating && !state.shieldCounterReady && !shieldDurationExpired
            && state.botShieldDisabledTicks <= 0 && state.botShieldCooldownTicks <= 0
            && distance <= 4.0 && !fallingCritRelease) shouldShield = true;
        if (postAttackShield && shieldEquipped && !shieldCoolingDown && !skipShieldOpening
            && !enemyEating && !targetInCobweb && !state.autoEating
            && state.botShieldDisabledTicks <= 0 && state.botShieldCooldownTicks <= 0
            && distance <= 4.0 && !fallingCritRelease) shouldShield = true;

        if (shouldShield && !state.botShielding) {
            bot.setCurrentHand(Hand.OFF_HAND);
            state.botShielding = true;
            if (hard && state.shieldPressureHits >= state.nextShieldTrapHit) {
                state.shieldPressureHits = 0;
                state.nextShieldTrapHit = 2 + RANDOM.nextInt(4);
            }
            state.botShieldTicks = 0;
            state.botShieldMaxTicks = 20 + RANDOM.nextInt(41); // 1 to 3 seconds maximum per raise
            state.botShieldLockTicks = 6 + RANDOM.nextInt(5);
        } else if (!shouldShield && state.botShielding) {
            bot.clearActiveItem();
            state.botShielding = false;
            state.botShieldTicks = 0;
        }
        if (shouldShield && state.botShielding && !bot.isUsingItem()) {
            bot.setCurrentHand(Hand.OFF_HAND);
        }
        if (state.botShielding && !bot.isUsingItem()) {
            // Maintain continuous offhand use rather than a one-tick shield tap.
            bot.setCurrentHand(Hand.OFF_HAND);
        }
        if (state.botShielding) state.botShieldTicks++;
    }

    private static boolean tickSmartWebHeal(ServerPlayerEntity bot, LivingEntity target, State state) {
        if (isCobwebbed(bot) || isCobwebbed(target) || target.distanceTo(bot) > 7.0f) return false;
        int placed = placeSmartPredictedWebs(bot, target, state, 3);
        if (placed == 0) return false;
        state.smartWebHealCooldown = 100;
        state.windChargeAttackPending = true;
        state.smartForceWindHealEat = true;
        state.smartWindHealCloseRange = Math.sqrt(bot.squaredDistanceTo(target)) <= 3.0;
        state.smartPostHitRetreatTicks = 20;
        return true;
    }

    private static boolean tickSmartWebPunish(ServerPlayerEntity bot, LivingEntity target, State state) {
        if (target == null || !target.isAlive() || target.distanceTo(bot) > 7.0f) return false;
        return placeSmartPredictedWebs(bot, target, state, 1) > 0;
    }

    private static int placeSmartPredictedWebs(ServerPlayerEntity bot, LivingEntity target, State state, int maximum) {
        int slot = -1;
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            if (bot.getInventory().getStack(i).isOf(Items.COBWEB)
                && bot.getInventory().getStack(i).getCount() >= maximum) { slot = i; break; }
        }
        if (slot < 0) return 0;
        Vec3d velocity = target.getVelocity();
        Vec3d acceleration = velocity.subtract(state.smartPreviousTargetVelocity);
        java.util.LinkedHashSet<BlockPos> predictions = new java.util.LinkedHashSet<>();
        for (int ticks : new int[] {2, 4, 6}) {
            Vec3d predicted = new Vec3d(target.getX(), target.getY(), target.getZ()).add(velocity.multiply(ticks))
                .add(acceleration.multiply(0.5 * ticks * ticks));
            predictions.add(BlockPos.ofFloored(predicted.x, predicted.y, predicted.z));
        }
        int placed = 0;
        for (BlockPos pos : predictions) {
            if (placed >= maximum) break;
            if (!bot.getEntityWorld().getBlockState(pos).isReplaceable()
                || !bot.getEntityWorld().getBlockState(pos.up()).isAir()) continue;
            if (bot.getEntityWorld().setBlockState(pos, Blocks.COBWEB.getDefaultState(), 3)) {
                bot.getInventory().getStack(slot).decrement(1);
                placed++;
            }
        }
        if (placed > 0) {
            bot.getInventory().markDirty();
            bot.playerScreenHandler.sendContentUpdates();
        }
        return placed;
    }

    private static int countEquippedArmorPieces(LivingEntity entity) {
        int count = 0;
        for (net.minecraft.entity.EquipmentSlot slot : new net.minecraft.entity.EquipmentSlot[] {
            net.minecraft.entity.EquipmentSlot.HEAD, net.minecraft.entity.EquipmentSlot.CHEST,
            net.minecraft.entity.EquipmentSlot.LEGS, net.minecraft.entity.EquipmentSlot.FEET
        }) {
            if (!entity.getEquippedStack(slot).isEmpty()) count++;
        }
        return count;
    }

    private static boolean trySmartNaturalWebEscape(ServerPlayerEntity bot) {
        var world = bot.getEntityWorld();
        BlockPos feet = bot.getBlockPos();
        Vec3d[] directions = new Vec3d[] {
            new Vec3d(1, 0, 0), new Vec3d(-1, 0, 0),
            new Vec3d(0, 0, 1), new Vec3d(0, 0, -1)
        };
        for (Vec3d direction : directions) {
            BlockPos next = feet.add((int) direction.x, 0, (int) direction.z);
            BlockPos nextHead = next.up();
            if (world.getBlockState(next).isOf(Blocks.COBWEB)
                || world.getBlockState(nextHead).isOf(Blocks.COBWEB)
                || !world.getBlockState(next).getCollisionShape(world, next).isEmpty()
                || !world.getBlockState(nextHead).getCollisionShape(world, nextHead).isEmpty()) continue;
            Vec3d movement = direction.multiply(0.16);
            Vec3d safe = chooseSafeCombatVelocity(bot, movement);
            if (safe == null) continue;
            bot.setVelocity(safe.x, bot.getVelocity().y, safe.z);
            bot.setSprinting(true);
            return true;
        }
        return false;
    }

    private static void updateSmartShielding(ServerPlayerEntity bot, LivingEntity target, State state,
                                              double distance, BotConfig config) {
        if (!config.shieldingEnabled || !hasItem(bot, "shield")) {
            if (state.botShielding || bot.isUsingItem()) bot.clearActiveItem();
            state.botShielding = false;
            state.smartShieldTicks = 0;
            return;
        }
        boolean eating = target.isUsingItem() && !target.getActiveItem().isEmpty()
            && isFoodItem(Registries.ITEM.getId(target.getActiveItem().getItem()).getPath());
        boolean lowTarget = target.getHealth() <= 12.0f;
        boolean lockIn = eating || lowTarget || state.smartLockInTicks > 0;
        if (state.smartAnnoyingTicks > 0 && state.botShieldDisabledTicks > 0
            && state.smartLongSpinTicks <= 0 && state.smartSpinTicks <= 0) {
            state.smartLongSpinTicks = 40;
        }
        if (lockIn || distance > 3.5 || state.botShieldDisabledTicks > 0
            || bot.getItemCooldownManager().isCoolingDown(Items.SHIELD.getDefaultStack())) {
            if (state.botShielding || bot.isUsingItem()) bot.clearActiveItem();
            state.botShielding = false;
            state.smartShieldTicks = 0;
            return;
        }
        if (state.botShielding && state.smartShieldTicks > 0) {
            state.smartShieldTicks--;
            bot.setCurrentHand(Hand.OFF_HAND);
            if (state.smartShieldTicks == 0) {
                bot.clearActiveItem();
                state.botShielding = false;
                state.smartShieldCooldown = 24 + RANDOM.nextInt(13);
                state.smartStrafeTicks = 12;
            }
            return;
        }
        boolean highHealthTarget = target.getHealth() / Math.max(1.0f, target.getMaxHealth()) >= 0.85f;
        boolean closeShieldDrop = distance <= 3.3 && state.smartShieldCooldown <= 0;
        boolean highHealthCycle = ((highHealthTarget && state.smartHitsSinceShield >= state.smartShieldHitsRequired)
                || state.smartArmorBreakTicks > 0 || state.smartAnnoyingTicks > 0)
            && distance <= 3.5 && state.smartShieldCooldown <= 0;
        boolean incomingThreat = (target instanceof PlayerEntity playerTarget
                && playerTarget.getAttackCooldownProgress(0.5f) >= 0.75f)
            || hasAxeOrMace(target);
        if ((closeShieldDrop || highHealthCycle) && incomingThreat) {
            if (!bot.getOffHandStack().isOf(Items.SHIELD)) equipOffhandFromInventory(bot, "shield");
            if (bot.getOffHandStack().isOf(Items.SHIELD)) {
                bot.setCurrentHand(Hand.OFF_HAND);
                state.botShielding = true;
                state.smartShieldTicks = 5 + RANDOM.nextInt(3);
                state.smartHitsSinceShield = 0;
                state.smartShieldHitsRequired = 2 + RANDOM.nextInt(2);
            }
        }
    }

    private static boolean hasItem(ServerPlayerEntity bot, String path) {
        for (int slot = 0; slot < bot.getInventory().size(); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty()) continue;
            String id = Registries.ITEM.getId(stack.getItem()).getPath();
            if (path.equals("_axe") ? id.endsWith("_axe") : id.equals(path)) return true;
        }
        return false;
    }

    private static boolean hasAxeInHands(LivingEntity entity) {
        for (ItemStack stack : new ItemStack[]{entity.getMainHandStack(), entity.getOffHandStack()}) {
            if (!stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).getPath().endsWith("_axe")) return true;
        }
        return false;
    }

    private static boolean hasAxeOrMace(LivingEntity entity) {
        for (ItemStack stack : new ItemStack[]{entity.getMainHandStack(), entity.getOffHandStack()}) {
            if (stack.isEmpty()) continue;
            String id = Registries.ITEM.getId(stack.getItem()).getPath();
            if (id.endsWith("_axe") || id.equals("mace")) return true;
        }
        return false;
    }

    private static void equipOffhandFromInventory(ServerPlayerEntity bot, String wanted) {
        var inventory = bot.getInventory();
        // Only scan the 36 main-inventory slots. Armor and offhand are equipment,
        // not source slots; excluding them prevents accidental equipment-slot swaps.
        int selectedHotbarSlot = inventory.getSelectedSlot();
        for (int slot = 0; slot < 36; slot++) {
            // Never pull the active main-hand stack into the offhand.
            if (slot == selectedHotbarSlot) continue;
            ItemStack candidate = inventory.getStack(slot);
            if (candidate.isEmpty() || !Registries.ITEM.getId(candidate.getItem()).getPath().equals(wanted)) continue;
            ItemStack previousOffhand = bot.getOffHandStack().copy();
            ItemStack replacement = candidate.copy();
            inventory.setStack(slot, previousOffhand);
            bot.equipStack(net.minecraft.entity.EquipmentSlot.OFFHAND, replacement);
            inventory.markDirty();
            bot.currentScreenHandler.sendContentUpdates();
            bot.playerScreenHandler.sendContentUpdates();
            return;
        }
    }

    private static void equipCombatWeapon(ServerPlayerEntity bot, LivingEntity target, State state) {
        if (state.autoEating && bot.isUsingItem() && !isStandingOnPressurePlate(target)) return;
        // Once the opponent is caught in a cobweb, the opening axe feint is over.
        // Do not keep holding an axe or a utility item while attacking a trapped target.
        if (isCobwebbed(target) && state.firstEncounterAxeActive) {
            state.firstEncounterAxeActive = false;
            state.firstEncounterAxeHits = 0;
            state.firstEncounterAxeHitsRequired = 0;
        }
        // Pressure-plate trap: stop presenting utility items and hold a real damage weapon.
        if (isStandingOnPressurePlate(target) && !state.axeBreakReady) {
            state.firstEncounterAxeActive = false;
            equipBestSword(bot);
            return;
        }
        if (state.firstEncounterAxeActive) {
            equipBestAxe(bot);
        } else if (state.axeBreakReady || state.unshieldPunishReady) {
            equipBestAxe(bot);
        } else {
            equipBestSword(bot);
        }
    }

    private static void equipBestAxe(ServerPlayerEntity bot) {
        var inventory = bot.getInventory();
        int bestSlot = -1;
        int bestScore = -1;
        // Search the whole inventory, not just the hotbar. A stored axe must be
        // moved into the selected hotbar slot before the shield-break attack.
        for (int slot = 0; slot < inventory.size(); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty()) continue;
            String id = Registries.ITEM.getId(stack.getItem()).getPath();
            if (!id.endsWith("_axe")) continue;
            int score = (id.startsWith("netherite_") ? 6 : id.startsWith("diamond_") ? 5
                : id.startsWith("iron_") ? 4 : id.startsWith("stone_") ? 3
                : id.startsWith("golden_") ? 2 : id.startsWith("wooden_") ? 1 : 0) * 1000
                + (stack.isDamageable() ? stack.getMaxDamage() - stack.getDamage() : 0);
            if (score > bestScore) { bestScore = score; bestSlot = slot; }
        }
        if (bestSlot >= 9) {
            inventory.swapSlotWithHotbar(bestSlot);
            bestSlot = inventory.getSelectedSlot();
        }
        if (bestSlot >= 0) inventory.setSelectedSlot(bestSlot);
    }

    private static boolean hasFoodInInventory(LivingEntity entity) {
        if (!(entity instanceof PlayerEntity player)) return false;
        for (int slot = 0; slot < player.getInventory().size(); slot++) {
            ItemStack stack = player.getInventory().getStack(slot);
            if (!stack.isEmpty() && isFoodItem(Registries.ITEM.getId(stack.getItem()).getPath())) return true;
        }
        return false;
    }

    private static boolean isFoodItem(String id) {
        return id.contains("apple") || id.contains("bread") || id.contains("beef")
            || id.contains("porkchop") || id.contains("chicken") || id.contains("mutton")
            || id.contains("rabbit") || id.contains("fish") || id.contains("potato")
            || id.contains("carrot") || id.contains("stew") || id.contains("cookie")
            || id.contains("melon") || id.contains("chorus_fruit") || id.contains("beetroot")
            || id.contains("pie") || id.contains("berries") || id.contains("kelp")
            || id.contains("honey_bottle") || id.contains("rotten_flesh") || id.contains("spider_eye");
    }

    private static int openingDelayTicks(ServerPlayerEntity bot, LivingEntity target) {
        BotConfig config = BotConfig.forBot(bot.getName().getString());
        int delayMs = config.firstEncounterDelayMinMs;
        if (config.firstEncounterDelayMaxMs > config.firstEncounterDelayMinMs) {
            delayMs += RANDOM.nextInt(config.firstEncounterDelayMaxMs - config.firstEncounterDelayMinMs + 1);
        }
        if ((!target.isOnGround() || target.getVelocity().y > 0.08)
            && RANDOM.nextFloat() < config.airborneEncounterDelayChance) delayMs += config.airborneEncounterDelayMs;
        return Math.max(1, (int)Math.round(delayMs / 50.0));
    }

    private static State newState(ServerPlayerEntity bot, LivingEntity target) {
        State state = new State();
        state.target = target.getUuid();
        state.botHealth = bot.getHealth();
        state.targetHealth = target.getHealth();
        state.lastCombatTick = serverTick;
        state.encounterTick = serverTick;
        state.skipOpeningShield = RANDOM.nextFloat() < 0.25f;
        state.smartHardNextRollTick = serverTick + 40L + RANDOM.nextInt(121);
        return state;
    }

    private static void updateCombatSignals(ServerPlayerEntity bot, LivingEntity target, State state) {
        float botHealth = bot.getHealth();
        float targetHealth = target.getHealth();

        if (botHealth < state.botHealth - 0.01f) {
            if (isSmart(bot) && state.smartHardBurst) {
                state.smartHardHitsRemaining = Math.max(0, state.smartHardHitsRemaining - 1);
                if (state.smartHardHitsRemaining == 0) {
                    state.smartHardBurst = false;
                    state.smartHardNextRollTick = serverTick + 60L + RANDOM.nextInt(161);
                }
            }
            state.lastCombatTick = serverTick;
            state.lastBotDamageTick = serverTick;
            String difficulty = combatDifficulty(bot);
            // During the opening of an encounter, an opponent's hit from 2.7-3.0
            // blocks away can make Easy/Medium deliberately whiff their next attack.
            double incomingHitDistance = Math.sqrt(bot.squaredDistanceTo(target));
            boolean openingEncounter = state.encounterActive
                && serverTick - state.encounterTick <= 80;
            if ((difficulty.equals("easy") || difficulty.equals("medium"))
                && openingEncounter
                && incomingHitDistance >= 2.7 && incomingHitDistance <= 3.0
                && RANDOM.nextFloat() < 0.85f) {
                state.comboWhiff = Math.max(state.comboWhiff, 1);
            }
            // No extra forced miss is applied when the bot is hit during a sneak window.
            if (state.positioningForBackstab || state.positioningForSideHit) {
                state.positioningForBackstab = false;
                state.positioningForSideHit = false;
                state.positioningTicks = 0;
                state.repositionSequence = false;
            }
            Map<UUID, Long> activeAttackers = RECENT_ATTACKERS.getOrDefault(key(bot.getName().getString()), Map.of());
            long recentAttackerCount = activeAttackers.entrySet().stream()
                .filter(entry -> serverTick - entry.getValue() <= 100
                    && bot.getEntityWorld().getEntity(entry.getKey()) instanceof PlayerEntity).count();
            state.critChainActive = recentAttackerCount >= 2;
            state.nextAggroRollTick = serverTick + 25;
            if (state.uppercutAwaitingNextHit) {
                state.uppercutInterrupted = true;
                state.uppercutAwaitingNextHit = false;
                state.uppercutReady = false;
                state.critJumpPending = false;
            }
            state.hitsTaken.addLast(serverTick);
            while (!state.hitsTaken.isEmpty() && serverTick - state.hitsTaken.peekFirst() > 40) {
                state.hitsTaken.removeFirst();
            }

            state.comboTakenCount = state.hitsTaken.size();
            state.successfulHitsInCombo = 0;
            // Removed extra combo whiffs; the central miss roll is the only miss source.
            if (state.hitsTaken.size() >= 2 && RANDOM.nextFloat() < 0.65f) state.preferredStrafeSign *= -1;

            // A heavy trade triggers a committed diagonal retreat, not a straight-line run.
            if (state.hitsTaken.size() >= 2 && BotConfig.forBot(bot.getName().getString()).disengaging) {
                state.movementMode = RANDOM.nextBoolean() ? 5 : 6;
                state.movementTicks = 8 + RANDOM.nextInt(5);
                state.disengageUntil = serverTick + state.movementTicks + 8;
                state.nextDisengageTick = serverTick + 45;
            }
            // Jump reset is performed by the bot entity only; real players are never controlled.
            state.hitsSinceJumpReset++;
            state.hitsSinceSideHit++;
            boolean resetJump = false;
            String resetMode = BotConfig.forBot(bot.getName().getString()).jumpResetMode;
            if (BotConfig.forBot(bot.getName().getString()).jumpReset) {
                if ("ALWAYS".equals(resetMode)) resetJump = true;
                else if ("RANDOM".equals(resetMode)) resetJump = state.hitsSinceJumpReset >= state.nextRandomJumpAt;
                else {
                    boolean targetInCobweb = bot.getEntityWorld().getBlockState(target.getBlockPos()).isOf(Blocks.COBWEB);
                    resetJump = state.hitsTaken.size() >= 2
                        || (targetInCobweb && RANDOM.nextFloat() < 0.85f)
                        || target.getHealth() <= 8.0f
                        || (state.hitSelect && RANDOM.nextFloat() < 0.65f);
                }
            }
            // Jump resets are imperfect: only react when the bot was facing the opponent,
            // and let stronger armor tiers react more reliably. Side/back hits keep their knockback.
            // Test whether the bot itself is facing its opponent. Comparing the
            // opponent's yaw to the bot's yaw was unrelated to hit direction and
            // suppressed jump resets for otherwise valid knockback trades.
            double towardX = target.getX() - bot.getX();
            double towardZ = target.getZ() - bot.getZ();
            float targetBearing = (float)(Math.atan2(towardZ, towardX) * 180.0 / Math.PI) - 90.0f;
            float facingYaw = MathHelper.wrapDegrees(targetBearing - bot.getYaw());
            boolean expectingHit = Math.abs(facingYaw) <= 55.0f;
            float resetChance = isHighTierThree(bot) ? 0.70f : 0.40f;
            if (resetJump && bot.isOnGround() && expectingHit && RANDOM.nextFloat() < resetChance) {
                bot.jump();
                state.hitsSinceJumpReset = 0;
                state.nextRandomJumpAt = 4 + RANDOM.nextInt(7);
            }
            // A small panic mistake can create a punishable, badly timed hop.
            if (bot.isOnGround()
                && (bot.getHealth() < 8.0f || state.hitsTaken.size() >= 3)
                && RANDOM.nextFloat() < 0.10f) {
                bot.addVelocity(0.0, 0.30, 0.0);
            }
            if (state.uppercutAwaitingNextHit) {
                state.uppercutInterrupted = true;
                state.uppercutAwaitingNextHit = false;
                state.uppercutReady = false;
            }

            // Only upward knockback received with this damage event arms P-crit.
            // Jump-reset/uppercut automation must never arm it.
            if (BotConfig.forBot(bot.getName().getString()).pCrit && bot.getVelocity().y > 0.08) {
                state.pCritGate = true;
                state.pCritWasAirborne = true;
            }

            if (state.hitsSinceSideHit >= 2 && BotConfig.forBot(bot.getName().getString()).sideHits) {
                // After taking a couple of hits, make a short diagonal reset instead
                // of backing straight away for two full seconds.
                state.movementMode = RANDOM.nextBoolean() ? 5 : 6;
                state.movementTicks = 8 + RANDOM.nextInt(5);
                // No forced whiff during disengage.
                state.hitsSinceSideHit = 0;
            }
            if (state.hitSelect) {
                state.hitSelect = false;
                state.hitSelectCounterHit = true;
                state.hitSelectPunishDelay = 2;
                state.hitSelectRangeTicks = 0;
            }
        }

        if (targetHealth < state.targetHealth - 0.01f) {
            Map<UUID, Integer> incomingStreaks = INCOMING_HIT_STREAKS.get(key(bot.getName().getString()));
            if (incomingStreaks != null) incomingStreaks.remove(target.getUuid());
            CobwebController.recordSuccessfulHit(bot, target);
            state.mediumShortOpening = false;
            state.lastCombatTick = serverTick;
            state.successfulHitsInCombo++;
            // Armor-disadvantage disengaging is a brief combat rhythm, not a permanent
            // retreat: after 2-4 landed hits, create a half-second diagonal reset only
            // while the opponent has both the health and armor advantage.
            if (state.armorDisadvantageMode && target.getHealth() > bot.getHealth()
                && state.successfulHitsInCombo >= state.armorDisengageHitThreshold
                && !isCobwebbed(target)) {
                state.movementMode = RANDOM.nextBoolean() ? 5 : 6;
                state.movementTicks = 10;
                state.disengageUntil = serverTick + 10;
                state.armorDisengageHitThreshold = 2 + RANDOM.nextInt(3);
                state.successfulHitsInCombo = 0;
                if (hasWindChargeInInventory(bot)) {
                    state.windChargeAttackPending = true;
                    state.nextWindchargeAttackTick = Math.min(state.nextWindchargeAttackTick, serverTick);
                }
            }
            if (combatDifficulty(bot).equals("medium")) {
                state.mediumSuccessfulHits++;
                if (state.mediumSuccessfulHits >= 3) {
                    double[] ranges = {2.2, 2.3, 2.4, 2.6};
                    state.mediumRolledRange = ranges[RANDOM.nextInt(ranges.length)];
                    state.mediumSuccessfulHits = 0;
                }
            }
            if (serverTick != state.lastBotDamageTick
                && ((state.successfulHitsInCombo >= 2 && state.successfulHitsInCombo <= 3
                    && RANDOM.nextFloat() < 0.50f)
                || (state.lastAttackWasSprint && state.successfulHitsInCombo == 1
                    && RANDOM.nextFloat() < 0.50f))) {
                state.critChainActive = true;
            }
            BotConfig config = BotConfig.forBot(bot.getName().getString());
            float sneakChance=combatDifficulty(bot).equals("medium")?0.16f:0.28f;
            if(config.sneakHit&&RANDOM.nextFloat()<sneakChance){state.sneakhitTicks=Math.max(1,config.sneakHitMinTicks+RANDOM.nextInt(Math.max(1,config.sneakHitMaxTicks-config.sneakHitMinTicks+1)));state.sneakNextAttack=RANDOM.nextFloat()<0.20f;bot.setSneaking(true);}
            if (state.wasSprintFallingAttack) {
                state.fallingTechLandingPending = true;
                state.wasSprintFallingAttack = false;
            }
            if (state.uppercutAwaitingNextHit && !state.uppercutInterrupted) {
                state.uppercutAwaitingNextHit = false;
                state.uppercutReady = true;
            }
            if (state.lastAttackWasSprint) {
                state.uppercutHitsCount++;
                if (state.uppercutHitsCount >= state.uppercutHitsRequired) {
                    state.uppercutReady = true;
                    state.uppercutHitsCount = 0;
                    state.uppercutHitsRequired = config.uppercutMinHits
                        + RANDOM.nextInt(Math.max(1, config.uppercutMaxHits - config.uppercutMinHits + 1));
                }
            }
            state.lastAttackWasSprint = false;
            if (bot.isOnGround()) state.groundHitPause = 3;

            // Randomly apply one configured tap after a successful bot hit.
            {
                int[] choices = new int[] {
                    BotConfig.forBot(bot.getName().getString()).wTap ? 4 : -1,
                    BotConfig.forBot(bot.getName().getString()).sTap ? 1 : -1,
                    BotConfig.forBot(bot.getName().getString()).aTap ? 2 : -1,
                    BotConfig.forBot(bot.getName().getString()).dTap ? 3 : -1
                };
                int available = 0;
                for (int choice : choices) if (choice >= 0) available++;
                if (available > 0) {
                    int selected = RANDOM.nextInt(available);
                    for (int choice : choices) if (choice >= 0 && selected-- == 0) {
                        state.movementMode = choice;
                        state.movementTicks = switch (choice) {
                            case 4 -> BotConfig.forBot(bot.getName().getString()).wTapTicks;
                            case 1 -> BotConfig.forBot(bot.getName().getString()).sTapTicks;
                            case 2 -> BotConfig.forBot(bot.getName().getString()).aTapTicks;
                            default -> BotConfig.forBot(bot.getName().getString()).dTapTicks;
                        };
                        break;
                    }
                }
            }
            // Side-hit repositioning is a bot movement choice, not a player control.
            if (BotConfig.forBot(bot.getName().getString()).sideHits && RANDOM.nextFloat() < 0.30f && state.movementMode != 1) {
                state.movementMode = RANDOM.nextBoolean() ? 2 : 3;
                state.movementTicks = 3 + RANDOM.nextInt(4);
                state.repositionSequence = true;
                state.hitsSinceSideHit = 0;
            }
        }

        state.botHealth = botHealth;
        state.targetHealth = targetHealth;
    }

    private static void updateEncounter(ServerPlayerEntity bot, LivingEntity target, State state, double distance) {
        // A broken/missing opponent helmet ends the armor-advantage retreat condition.
        // Clear a stale backpedal immediately instead of leaving the bot in a permanent run-away state.
        boolean armorRetreatStillValid = isMissingArmor(bot) && !isMissingArmor(target)
            && hasIntactHelmet(target) && target.getHealth() > bot.getHealth();
        if (state.armorDisadvantageMode && !armorRetreatStillValid) {
            if (state.movementMode == 1) state.movementMode = 0;
            state.movementTicks = 0;
            state.disengageUntil = 0;
        }
        state.armorDisadvantageMode = armorRetreatStillValid;
        while (!state.hitsTaken.isEmpty() && serverTick - state.hitsTaken.peekFirst() > 40) {
            state.hitsTaken.removeFirst();
        }
        if(combatDifficulty(bot).equals("medium")&&state.successfulHitsInCombo>=2&&!state.mediumRetreatTriggered&&distance>=4.0&&distance<=10.0){state.mediumRetreatTriggered=true;state.openingDelay=Math.max(state.openingDelay,10);state.mediumRetreatMisses=0;}
        if (!state.encounterActive
            && distance >= BotConfig.forBot(bot.getName().getString()).firstEncounterRangeMin
            && distance <= BotConfig.forBot(bot.getName().getString()).firstEncounterRangeMax
            && (state.firstEncounter || serverTick - state.lastCombatTick >= 100)) {
            state.encounterActive = true;
            state.encounterTick = serverTick;
            state.mediumRetreatMisses=0;state.mediumRetreatTriggered=false;
            state.initialRangeTicks = 20;
            state.firstShieldJumpStarted = false;
            state.firstShieldJumpDone = false;
            state.mediumShortOpening = combatDifficulty(bot).equals("medium")
                && RANDOM.nextFloat() < 0.60f;
            if (state.mediumShortOpening) {
                state.openingDelay = 6; // 300 ms at 20 server ticks per second.
            }
            state.lastCombatTick = serverTick;
            state.hitSelect = BotConfig.forBot(bot.getName().getString()).hitSelect && RANDOM.nextFloat() < 0.45f;
            state.hitSelectTicks = 40; // about two seconds
            // Each newly detected encounter gets one opening delay; there are no extra
            // reaction delays when the bot re-enters attack range during that encounter.
            state.openingDelay = Math.max(state.openingDelay, openingDelayTicks(bot, target));
            String encounterDifficulty = combatDifficulty(bot);
            if ((encounterDifficulty.equals("hard") || encounterDifficulty.equals("medium"))
                && RANDOM.nextFloat() < 0.25f) {
                state.openingDelay += 12; // 0.6-second reaction delay, rolled on 25% of encounters.
            }
            state.firstEncounter = false;
            {
                BotConfig profile = BotConfig.forBot(bot.getName().getString());
                boolean chooseBackstab = profile.backstab && profile.sideHits
                    ? RANDOM.nextBoolean() : profile.backstab;
                if (chooseBackstab && distance <= 4.0) {
                    state.positioningForBackstab = true;
                    state.backstabPositioned = false;
                    state.backstabHits = 0;
                    state.backstabStopAfterHits = 1 + RANDOM.nextInt(2);
                    state.positioningForSideHit = false;
                    state.positioningTicks = 0;
                    state.repositionSequence = true;
                    state.positioningSideSign = RANDOM.nextBoolean() ? -1 : 1;
                    state.movementMode = RANDOM.nextBoolean() ? 2 : 3;
                    state.movementTicks = 12;
                } else if (profile.sideHits && distance <= 4.0) {
                    state.positioningForSideHit = true;
                    state.positioningForBackstab = false;
                    state.positioningTicks = 0;
                    state.repositionSequence = true;
                    state.positioningSideSign = RANDOM.nextBoolean() ? -1 : 1;
                    state.movementMode = RANDOM.nextBoolean() ? 2 : 3;
                    state.movementTicks = 10;
                }
                if (!state.positioningForBackstab && !state.positioningForSideHit
                    && distance > 2.9 && profile.jukes && profile.backawayJuke && RANDOM.nextFloat() < 0.35f) {
                    state.movementMode = 1;
                    state.movementTicks = profile.backawayMinTicks
                        + RANDOM.nextInt(Math.max(1, profile.backawayMaxTicks - profile.backawayMinTicks + 1));
                }
            }
        }

        if (state.hitSelect) {
            if (distance <= 4.0) state.hitSelectRangeTicks++;
            else state.hitSelectRangeTicks = 0;
            // Keep the select window active as the opponent closes; a received hit
            // releases a counter immediately, otherwise this short window expires.
            if (state.hitSelectTicks-- <= 0 || state.hitSelectRangeTicks >= 40) {
                state.hitSelect = false;
                state.hitSelectRangeTicks = 0;
            }
        }

        if (state.encounterActive && serverTick - state.lastCombatTick > 80) {
            state.encounterActive = false;
        }

        if (state.positioningForBackstab || state.positioningForSideHit) {
            state.positioningTicks++;
            double yaw = Math.toRadians(target.getYaw());
            Vec3d forward = new Vec3d(-Math.sin(yaw), 0.0, Math.cos(yaw));
            Vec3d toBot = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
            if (toBot.lengthSquared() > 0.0001) {
                double facingDot = toBot.normalize().dotProduct(forward);
                boolean reached = state.positioningForBackstab ? facingDot < -0.55 : Math.abs(facingDot) < 0.42;
                if (reached) {
                    boolean wasBackstab = state.positioningForBackstab;
                    state.positioningForBackstab = false;
                    state.positioningForSideHit = false;
                    state.positioningTicks = 0;
                    state.repositionSequence = false;
                    if (wasBackstab) state.backstabPositioned = true;
                    if (wasBackstab && bot.isOnGround()) {
                        bot.jump();
                        state.critJumpPending = true;
                    }
                }
            }
            if (state.positioningTicks > 32) {
                boolean failedBackstab = state.positioningForBackstab;
                state.positioningForBackstab = false;
                state.positioningForSideHit = false;
                state.positioningTicks = 0;
                state.repositionSequence = false;
                if (failedBackstab) {
                    state.backstabPositioned = true;
                    state.movementMode = 0;
                    state.movementTicks = 0;
                }
            }
        }

        // Occasional configurable backaway juke around close range.
        // Read an opponent retreating for at least one second; occasionally answer with a
        // controlled feint instead of permanently chasing their back.
        if (state.previousTargetDistance >= 0.0 && distance > state.previousTargetDistance + 0.025) {
            state.targetRetreatTicks++;
        } else {
            state.targetRetreatTicks = Math.max(0, state.targetRetreatTicks - 2);
        }
        state.previousTargetDistance = distance;
        boolean suppressJukesForFoodFinish = hasFoodInInventory(bot) && target.getHealth() <= 10.0f;
        if (suppressJukesForFoodFinish && state.jukeStep > 0) {
            // Once a food-carrying bot has a low-health opponent, stop any active
            // lateral feint/fake-approach sequence and commit to the chase.
            state.jukeStep = 0;
            if (state.movementMode == 1 || state.movementMode == 4
                || state.movementMode == 7 || state.movementMode == 8
                || state.movementMode == 9) {
                state.movementMode = 0;
                state.movementTicks = 0;
            }
        }
        if (!suppressJukesForFoodFinish && BotConfig.forBot(bot.getName().getString()).jukes && state.jukeStep == 0 && state.movementTicks <= 0
            && (bot.isOnGround() || countBotsTargeting(target) >= 3)
            && serverTick >= state.nextJukeTick && distance >= 3.0
            && ((state.hitsTaken.size() >= 2) || state.targetRetreatTicks >= 20
                || (distance >= 4.0 && RANDOM.nextFloat() < 0.035f))) {
            state.jukeStep = 1;
            // A bait can start with a short backstep, a lateral feint, or a hard stop.
            // It is allowed to happen outside immediate attack range; it should not
            // turn into a permanent retreat because the sequence has a clear commit phase.
            float baitRoll = RANDOM.nextFloat();
            if (baitRoll < 0.28f) {
                state.movementMode = 1;
                state.movementTicks = 3 + RANDOM.nextInt(3);
            } else if (baitRoll < 0.62f) {
                state.movementMode = 4;
                state.movementTicks = 2 + RANDOM.nextInt(3);
            } else {
                state.movementMode = RANDOM.nextBoolean() ? 7 : 8;
                state.movementTicks = 4 + RANDOM.nextInt(4);
            }
            state.targetRetreatTicks = 0;
            state.nextJukeTick = serverTick + 60;
        }

        if (!suppressJukesForFoodFinish && BotConfig.forBot(bot.getName().getString()).jukes && BotConfig.forBot(bot.getName().getString()).backawayJuke && distance >= 2.65 && distance <= 2.95
            && state.movementTicks <= 0 && RANDOM.nextFloat() < 0.12f) {
            state.movementMode = 1;
            state.movementTicks = BotConfig.forBot(bot.getName().getString()).backawayMinTicks + RANDOM.nextInt(Math.max(1, BotConfig.forBot(bot.getName().getString()).backawayMaxTicks - BotConfig.forBot(bot.getName().getString()).backawayMinTicks + 1));
        }

        // Close-range side reposition window.
        if (BotConfig.forBot(bot.getName().getString()).sideHits && distance <= 3.0 && !state.wasWithinBackstabRange) {
            state.wasWithinBackstabRange = true;
            if (state.movementMode != 1 && state.movementTicks <= 0 && RANDOM.nextFloat() < 0.50f) {
                state.movementMode = 2 + RANDOM.nextInt(2);
                state.movementTicks = 2 + RANDOM.nextInt(3);
                state.repositionSequence = true;
                state.hitsSinceSideHit = 0;
            }
        } else if (distance > 3.0) {
            state.wasWithinBackstabRange = false;
        }
    }

    /** Nearby-web avoidance: side hazards cause lateral movement only; front hazards cause a jump across. */
    /**
     * Smart chooses a low-web-density lane before committing to a chase. If every
     * nearby lane is webbed, it makes a timed forward jump to try to cross the
     * immediate web instead of repeatedly walking into it.
     */
    private static void dodgeSmartCobwebs(ServerPlayerEntity bot, LivingEntity target, State state) {
        if (state.smartWebJumpCooldown > 0) state.smartWebJumpCooldown--;
        Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        if (toward.lengthSquared() < 1.0E-5) return;
        toward = toward.normalize();
        Vec3d side = new Vec3d(-toward.z, 0.0, toward.x);
        Vec3d[] lanes = new Vec3d[] {
            toward, toward.add(side.multiply(0.65)).normalize(),
            toward.subtract(side.multiply(0.65)).normalize(),
            side, side.multiply(-1.0),
            toward.multiply(-1.0).add(side.multiply(0.65)).normalize(),
            toward.multiply(-1.0).subtract(side.multiply(0.65)).normalize(),
            toward.multiply(-1.0)
        };
        double[] deviation = new double[] {0.0, 0.35, 0.35, 0.9, 0.9, 1.2, 1.2, 1.5};
        int bestIndex = 0;
        int bestWebScore = Integer.MAX_VALUE;
        double bestScore = Double.MAX_VALUE;
        int[] scores = new int[lanes.length];
        for (int i = 0; i < lanes.length; i++) {
            scores[i] = smartWebLaneScore(bot, lanes[i]);
            double score = scores[i] * 8.0 + deviation[i];
            if (score < bestScore) {
                bestScore = score;
                bestWebScore = scores[i];
                bestIndex = i;
            }
        }
        boolean directWebAhead = hasSmartWebAtDistance(bot, toward, 0.85, 1.45);
        boolean everyLaneBlocked = bestWebScore > 0;
        if (directWebAhead && everyLaneBlocked && state.smartWebJumpCooldown <= 0
            && bot.isOnGround() && !bot.isTouchingWater() && !bot.isClimbing()) {
            bot.jump();
            state.smartWebJumpCooldown = 12;
            bot.setVelocity(toward.x * 0.24, bot.getVelocity().y, toward.z * 0.24);
            bot.setSprinting(true);
            return;
        }
        if (bestWebScore > 0 || scores[0] > 0) {
            Vec3d chosen = lanes[bestIndex].multiply(0.28);
            Vec3d safe = chooseSafeCombatVelocity(bot, chosen);
            if (safe != null && smartWebLaneScore(bot, safe.normalize()) == 0) {
                bot.setVelocity(safe.x, bot.getVelocity().y, safe.z);
                bot.setSprinting(true);
            } else if (directWebAhead && everyLaneBlocked && bot.isOnGround()
                && state.smartWebJumpCooldown <= 0) {
                bot.jump();
                state.smartWebJumpCooldown = 12;
                bot.setVelocity(toward.x * 0.24, bot.getVelocity().y, toward.z * 0.24);
            } else {
                bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
                bot.setSprinting(false);
            }
        }
    }

    private static int smartWebLaneScore(ServerPlayerEntity bot, Vec3d direction) {
        var world = bot.getEntityWorld();
        int score = 0;
        for (double distance : new double[] {0.45, 0.9, 1.35, 1.8, 2.25}) {
            BlockPos feet = BlockPos.ofFloored(bot.getX() + direction.x * distance,
                bot.getY(), bot.getZ() + direction.z * distance);
            for (int y = 0; y <= 1; y++) {
                if (world.getBlockState(feet.up(y)).isOf(Blocks.COBWEB)) score += 2;
                for (int[] side : new int[][] {{1,0},{-1,0},{0,1},{0,-1}}) {
                    BlockPos adjacent = feet.add(side[0], y, side[1]);
                    if (world.getBlockState(adjacent).isOf(Blocks.COBWEB)) score++;
                }
            }
        }
        return score;
    }

    private static boolean hasSmartWebAtDistance(ServerPlayerEntity bot, Vec3d direction,
                                                  double minimum, double maximum) {
        var world = bot.getEntityWorld();
        for (double distance = minimum; distance <= maximum; distance += 0.2) {
            BlockPos feet = BlockPos.ofFloored(bot.getX() + direction.x * distance,
                bot.getY(), bot.getZ() + direction.z * distance);
            if (world.getBlockState(feet).isOf(Blocks.COBWEB)
                || world.getBlockState(feet.up()).isOf(Blocks.COBWEB)) return true;
        }
        return false;
    }

    private static void dodgeNearbyCobweb(ServerPlayerEntity bot, State state) {
        if (state.cobwebDodgeCooldown > 0) {
            state.cobwebDodgeCooldown--;
            return;
        }
        var world = bot.getEntityWorld();
        double yaw = Math.toRadians(bot.getYaw());
        Vec3d forward = new Vec3d(-Math.sin(yaw), 0.0, Math.cos(yaw)).normalize();
        Vec3d right = new Vec3d(Math.cos(yaw), 0.0, Math.sin(yaw)).normalize();
        BlockPos base = bot.getBlockPos();
        boolean front = nearbyCobweb(world, base, forward);
        boolean left = nearbyCobweb(world, base, right.multiply(-1.0));
        boolean rightSide = nearbyCobweb(world, base, right);
        if (!front && !left && !rightSide) return;

        Vec3d move;
        if (left && rightSide) {
            move = forward.multiply(0.24);
        } else if (left) {
            move = right.multiply(0.24);
        } else if (rightSide) {
            move = right.multiply(-0.24);
        } else {
            move = forward.multiply(0.26);
            if (front && bot.isOnGround()) bot.jump();
        }
        bot.setVelocity(move.x, bot.getVelocity().y, move.z);
        bot.setSprinting(true);
        state.cobwebDodgeCooldown = 8;
    }

    private static boolean nearbyCobweb(net.minecraft.world.World world, BlockPos base, Vec3d direction) {
        int dx = (int)Math.round(direction.x);
        int dz = (int)Math.round(direction.z);
        if (dx == 0 && dz == 0) return false;
        for (int y = 0; y <= 1; y++) {
            if (world.getBlockState(base.add(dx, y, dz)).isOf(Blocks.COBWEB)) return true;
        }
        return false;
    }

    private static void updateMovement(ServerPlayerEntity bot, LivingEntity target, State state, double distance) {
        double shieldMoveMultiplier = bot.isUsingItem()
            && bot.getActiveItem().isOf(Items.SHIELD) ? 0.2 : 1.0;
        if (shieldMoveMultiplier < 1.0) {
            Vec3d velocity = bot.getVelocity();
            bot.setVelocity(velocity.x * shieldMoveMultiplier, velocity.y, velocity.z * shieldMoveMultiplier);
            bot.setSprinting(false);
        }
        if(bot.horizontalCollision&&bot.isOnGround()&&state.obstacleJumpCooldown<=0&&!bot.isTouchingWater()&&!bot.isClimbing()&&!state.positioningForBackstab){bot.jump();state.obstacleJumpCooldown=12;}
        String difficulty = combatDifficulty(bot);
        if (isSmart(bot)) {
            if (state.smartHardBurstCooldown > 0) state.smartHardBurstCooldown--;
            if (state.smartHardBurstTicks <= 0 && state.smartHardBurstCooldown <= 0
                && distance >= 2.6 && distance <= 7.5 && RANDOM.nextFloat() < 0.0045f) {
                state.smartHardBurstTicks = 40 + RANDOM.nextInt(41);
                state.smartHardBurstCooldown = 180 + RANDOM.nextInt(241);
                state.preferredStrafeSign = RANDOM.nextBoolean() ? -1 : 1;
            }
            if (state.smartHardBurstTicks > 0) {
                Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
                if (toward.lengthSquared() > 1.0E-5) {
                    toward = toward.normalize();
                    Vec3d side = new Vec3d(-toward.z, 0.0, toward.x)
                        .multiply(state.preferredStrafeSign * 0.20);
                    Vec3d pressure = toward.multiply(distance > 3.0 ? 0.19 : -0.07).add(side);
                    Vec3d safe = chooseSafeCombatVelocity(bot, pressure);
                    if (safe != null) bot.setVelocity(safe.x, bot.getVelocity().y, safe.z);
                    bot.setSprinting(safe != null);
                }
                state.smartHardBurstTicks--;
                return;
            }
            if (state.smartHitStrafeTicks > 0) {
                Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
                if (toward.lengthSquared() > 1.0E-5) {
                    toward = toward.normalize();
                    Vec3d side = new Vec3d(-toward.z, 0.0, toward.x)
                        .multiply(state.preferredStrafeSign * 0.18);
                    Vec3d move = state.smartHitStrafeTicks > 2
                        ? toward.multiply(-0.10).add(side) : toward.multiply(0.10).subtract(side);
                    Vec3d safe = chooseSafeCombatVelocity(bot, move);
                    if (safe != null) bot.setVelocity(safe.x, bot.getVelocity().y, safe.z);
                }
                state.smartHitStrafeTicks--;
                bot.setSprinting(true);
                return;
            }
            if (state.smartStrafeTicks > 0) {
                Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
                if (toward.lengthSquared() > 1.0E-5) {
                    toward = toward.normalize();
                    Vec3d side = new Vec3d(-toward.z, 0.0, toward.x)
                        .multiply(state.preferredStrafeSign * 0.17);
                    Vec3d move = toward.multiply(0.12).add(side);
                    Vec3d safe = chooseSafeCombatVelocity(bot, move);
                    if (safe != null) bot.setVelocity(safe.x, bot.getVelocity().y, safe.z);
                }
                bot.setSprinting(true);
                state.smartStrafeTicks--;
                return;
            }
            if (state.smartArmorBreakTicks > 0 && distance >= 3.5
                && state.smartBackTicks <= 0 && RANDOM.nextFloat() < 0.12f) {
                state.smartBackTicks = 5 + RANDOM.nextInt(4);
            }
            Vec3d targetVelocity = target.getVelocity();
            Vec3d awayDirection = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
            if (awayDirection.lengthSquared() > 1.0E-5) {
                Vec3d acceleration = targetVelocity.subtract(state.smartPreviousTargetVelocity);
                boolean acceleratingAtBot = state.smartHasPreviousTargetVelocity
                    && acceleration.dotProduct(awayDirection.normalize()) > 0.035;
                if (distance >= 3.2 && distance <= 6.0 && acceleratingAtBot
                    && state.smartBackTicks <= 0 && state.smartSpinTicks <= 0
                    && !state.botShielding && !state.autoEating) {
                    state.smartBackTicks = 5 + RANDOM.nextInt(4);
                }
            }
            state.smartPreviousTargetVelocity = targetVelocity;
            state.smartHasPreviousTargetVelocity = true;
            if (state.smartBackTicks > 0) {
                moveForwardLookingBack(bot, target);
                state.smartBackTicks--;
                return;
            }
            if (state.smartSpinTicks > 0 || state.smartLongSpinTicks > 0) {
                moveForwardLookingBack(bot, target);
                float targetYaw = yawToTarget(bot, target);
                bot.setYaw(targetYaw);
                bot.setHeadYaw(targetYaw);
                if (state.smartSpinTicks > 0) state.smartSpinTicks--;
                else state.smartLongSpinTicks--;
                if (state.smartSpinTicks == 0 && state.smartLongSpinTicks == 0) {
                    state.smartSpinAxePending = true;
                    equipBestAxe(bot);
                }
                return;
            }
            if (state.smartPostHitRetreatTicks > 0) {
                moveForwardLookingBack(bot, target);
                state.smartPostHitRetreatTicks--;
                return;
            }
            if (distance <= 4.0 && state.smartSpinTicks == 0 && state.smartLongSpinTicks == 0
                && !state.botShielding && !state.autoEating && RANDOM.nextFloat() < 0.0035f) {
                state.smartSpinTicks = 10;
                if (RANDOM.nextFloat() < 0.20f) state.smartLongSpinTicks = 30;
                equipBestAxe(bot);
                moveForwardLookingBack(bot, target);
                return;
            }
            if (distance <= 3.3 && state.smartAnnoyingTicks <= 0 && !state.autoEating
                && !state.botShielding && RANDOM.nextFloat() < 0.0015f) {
                state.smartAnnoyingTicks = 100;
                state.smartAnnoyingHits = 0;
                state.smartAnnoyingHitsRequired = 2 + RANDOM.nextInt(2);
                equipBestAxe(bot);
            }
        }
        boolean targetHoldingFood = isFoodItem(Registries.ITEM.getId(target.getMainHandStack().getItem()).getPath())
            || isFoodItem(Registries.ITEM.getId(target.getOffHandStack().getItem()).getPath())
            || (target.isUsingItem() && !target.getActiveItem().isEmpty()
                && isFoodItem(Registries.ITEM.getId(target.getActiveItem().getItem()).getPath()));
        boolean foodAdvantageNoStrafe = hasFoodInInventory(bot)
            && distance >= 3.1
            && target.getHealth() <= 10.0f
            && bot.getHealth() >= target.getHealth() + 3.0f;
        boolean suppressStrafe = foodAdvantageNoStrafe
            || (distance >= 3.0 && hasFoodInInventory(target)
                && (target.getHealth() <= 8.0f || targetHoldingFood));
        // A head-webbed opponent is a committed close-pressure target. Do not let
        // crouch-hit, backaway, juke, or reposition states leave the bot parked at range.
        boolean targetHeadWebbed = isHeadWebbed(target);
        double horizontalTargetDistance = Math.sqrt(
            Math.pow(target.getX() - bot.getX(), 2.0)
                + Math.pow(target.getZ() - bot.getZ(), 2.0));
        if (targetHeadWebbed && horizontalTargetDistance > 2.7) {
            state.movementMode = 0;
            state.movementTicks = 0;
            state.jukeStep = 0;
            state.baitTicks = 0;
            state.baitSpinTicks = 0;
            state.positioningForBackstab = false;
            state.positioningForSideHit = false;
            state.repositionSequence = false;
            state.disengageUntil = 0;
            state.neutralStrafeTicks = 0;
            state.sneakNextAttack = false;
            bot.setSneaking(false);
            Vec3d closePressure = new Vec3d(target.getX() - bot.getX(), 0.0,
                target.getZ() - bot.getZ());
            if (closePressure.lengthSquared() > 0.0001) {
                closePressure = closePressure.normalize().multiply(0.26);
            }
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setVelocity(closePressure.x * shieldMoveMultiplier, bot.getVelocity().y,
                closePressure.z * shieldMoveMultiplier);
            bot.setSprinting(shieldMoveMultiplier >= 1.0 && bot.isOnGround());
            return;
        }
        if (suppressStrafe) {
            state.neutralStrafeTicks = 0;
            if (foodAdvantageNoStrafe) {
                // Keep food-kit bots on a straight approach/backpedal lane while
                // they have the requested health advantage at medium range.
                if (state.movementMode == 5 || state.movementMode == 6) {
                    state.movementMode = 1; // Preserve retreat, remove its diagonal component.
                } else if (state.movementMode == 2 || state.movementMode == 3
                    || state.movementMode == 7 || state.movementMode == 8) {
                    state.movementMode = 0;
                    state.movementTicks = 0;
                }
                state.jukeStep = 0;
                state.repositionSequence = false;
                state.positioningForSideHit = false;
            } else {
                if (state.movementMode == 2 || state.movementMode == 3) {
                    state.movementMode = 0;
                    state.movementTicks = 0;
                }
                state.positioningForSideHit = false;
            }
        }
        if (state.firstEncounterAxeActive) {
            Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
            double horizontalDistance = toward.length();
            Vec3d desired = Vec3d.ZERO;
            double minimumGap = isCobwebbed(target) ? 2.70 : 2.50;
            if (horizontalDistance > minimumGap + 0.20 && horizontalDistance > 0.0001) {
                desired = toward.normalize().multiply(0.20);
            } else if (horizontalDistance < minimumGap && horizontalDistance > 0.0001) {
                desired = toward.normalize().multiply(-0.16);
            }
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setVelocity(desired.x * shieldMoveMultiplier, bot.getVelocity().y, desired.z * shieldMoveMultiplier);
            bot.setSprinting(shieldMoveMultiplier >= 1.0 && bot.isOnGround());
            return;
        }
        if ((difficulty.equals("medium") || difficulty.equals("hard")) && bot.getHealth() <= 8.0f
            && distance <= 3.3 && distance > 1.65 && state.baitTicks <= 0
            && RANDOM.nextFloat() < 0.60f) {
            state.baitTicks = 18 + RANDOM.nextInt(17);
            state.baitSpinTicks = RANDOM.nextFloat() < 0.25f ? 20 : 0;
            if (bot.isOnGround()) bot.jump();
        }
        if (state.baitTicks > 0) {
            if (distance <= 1.65) {
                state.baitTicks = 0;
            } else {
                state.baitTicks--;
                if (state.baitSpinTicks > 0) {
                    bot.setYaw(bot.getYaw() + 18.0f);
                    bot.setHeadYaw(bot.getYaw());
                    state.baitSpinTicks--;
                }
                Vec3d away = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
                Vec3d side = new Vec3d(-away.z, 0.0, away.x);
                if (away.lengthSquared() > 0.0001) {
                    away = away.normalize();
                    double sign = RANDOM.nextBoolean() ? 1.0 : -1.0;
                    Vec3d movement = away.multiply(0.20).add(side.normalize().multiply(sign * 0.13));
                    bot.setVelocity(movement.x * shieldMoveMultiplier, bot.getVelocity().y, movement.z * shieldMoveMultiplier);
                    bot.setSprinting(shieldMoveMultiplier >= 1.0);
                    if (bot.isOnGround() && RANDOM.nextFloat() < 0.08f) bot.jump();
                    if (RANDOM.nextFloat() < 0.12f) bot.setYaw(bot.getYaw() + (RANDOM.nextBoolean() ? 90.0f : -90.0f));
                }
                return;
            }
        }
        // Jukes are ground-only unless at least three bots are focused on the same target.
        if (state.jukeStep > 0 && !bot.isOnGround() && countBotsTargeting(target) < 3) {
            state.jukeStep = 0;
            if (state.movementMode == 4 || state.movementMode == 7
                || state.movementMode == 8 || state.movementMode == 9) {
                state.movementMode = 0;
                state.movementTicks = 0;
            }
        }
        // At neutral range, hold a wide diagonal lane for a meaningful interval.
        if (!suppressStrafe && distance >= 6.0 && distance <= 15.0 && state.neutralStrafeTicks <= 0
            && BotConfig.forBot(bot.getName().getString()).jukes && BotConfig.forBot(bot.getName().getString()).strafing) {
            state.neutralStrafeSign = RANDOM.nextFloat() < 0.60f ? state.preferredStrafeSign : -state.preferredStrafeSign;
            state.neutralStrafeTicks = 12 + RANDOM.nextInt(5);
        }
        if (state.neutralStrafeTicks > 0) state.neutralStrafeTicks--;
        int desiredStrafeSign = state.neutralStrafeTicks > 0 ? state.neutralStrafeSign
            : (state.movementMode == 2 ? -1 : state.movementMode == 3 ? 1 : 0);
        if (suppressStrafe) desiredStrafeSign = 0;
        if (desiredStrafeSign != 0 && state.lastStrafeSign != 0
            && desiredStrafeSign != state.lastStrafeSign && state.strafeNeutralTicks <= 0) {
            state.strafeNeutralTicks = 2 + RANDOM.nextInt(2);
        }
        if (state.strafeNeutralTicks > 0) state.strafeNeutralTicks--;
        if (desiredStrafeSign != 0 && state.strafeNeutralTicks <= 0) state.lastStrafeSign = desiredStrafeSign;
        double strafeChance = switch (combatDifficulty(bot)) {
            case "hard" -> 0.19;
            case "medium" -> 0.13;
            case "normal" -> 0.08;
            default -> 0.045;
        };
        if (!suppressStrafe && state.movementTicks <= 0 && state.movementMode == 0 && BotConfig.forBot(bot.getName().getString()).strafing
            && distance > 2.7 && distance < 5.5 && RANDOM.nextDouble() < strafeChance) {
            state.movementMode = RANDOM.nextBoolean() ? 2 : 3;
            state.movementTicks = 5 + RANDOM.nextInt(4);
        }
        if (state.movementTicks > 0) {
            state.movementTicks--;
        } else if (state.jukeStep == 1) {
            state.jukeStep = 2;
            state.movementMode = 4;
            state.movementTicks = 2 + RANDOM.nextInt(2);
        } else if (state.jukeStep == 2) {
            state.jukeStep = 3;
            state.movementMode = 9;
            state.movementTicks = 4 + RANDOM.nextInt(3);
        } else if (state.jukeStep == 3) {
            state.jukeStep = 4;
            state.movementMode = RANDOM.nextBoolean() ? 7 : 8;
            state.movementTicks = 4 + RANDOM.nextInt(4);
        } else if (state.jukeStep == 4) {
            state.jukeStep = 0;
            state.movementMode = 0; // Commit after the fake approach and lateral cut.
            state.movementTicks = 0;
            state.nextJukeTick = serverTick + 50 + RANDOM.nextInt(51);
        } else if (state.repositionSequence && state.movementMode == 2) {
            state.movementMode = 3;
            state.movementTicks = 3 + RANDOM.nextInt(3);
            state.repositionSequence = false;
        } else if (state.movementMode != 0) {
            state.movementMode = 0;
            state.repositionSequence = false;
        }

        Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        if (toward.lengthSquared() < 0.0001) {
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setSprinting(false);
            bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
            return;
        }

        toward = toward.normalize();
        Vec3d side = new Vec3d(-toward.z, 0.0, toward.x);
        if (state.autoEating && bot.isUsingItem()) {
            moveBackwardWhileEating(bot, target);
            return;
        }
        boolean allowClosePressure = state.hitSelect || state.critChainActive || state.critJumpPending
            || !bot.isOnGround() || !target.isOnGround() || target.getHealth() <= 8.0f;
        boolean closeCommit = distance <= 2.0 && (distance > 1.5 || allowClosePressure);
        Vec3d horizontal = Vec3d.ZERO;
        if (closeCommit && BotConfig.forBot(bot.getName().getString()).backstab) {
            double targetYaw = Math.toRadians(target.getYaw());
            Vec3d targetForward = new Vec3d(-Math.sin(targetYaw), 0.0, Math.cos(targetYaw));
            Vec3d behind = new Vec3d(target.getX(), 0.0, target.getZ()).add(targetForward.multiply(-0.75));
            Vec3d desired = behind.subtract(new Vec3d(bot.getX(), 0.0, bot.getZ()));
            if (desired.lengthSquared() > 0.0001) toward = desired.normalize();
        } else if (state.repositionSequence && distance <= 4.5) {
            double targetYaw = Math.toRadians(target.getYaw());
            Vec3d targetForward = new Vec3d(-Math.sin(targetYaw), 0.0, Math.cos(targetYaw));
            Vec3d desiredPoint;
            if (state.positioningForSideHit) {
                Vec3d targetSide = new Vec3d(-targetForward.z, 0.0, targetForward.x);
                desiredPoint = new Vec3d(target.getX(), 0.0, target.getZ())
                    .add(targetSide.multiply(state.positioningSideSign * 2.60));
            } else {
                desiredPoint = new Vec3d(target.getX(), 0.0, target.getZ()).add(targetForward.multiply(-2.60));
            }
            Vec3d desired = desiredPoint.subtract(new Vec3d(bot.getX(), 0.0, bot.getZ()));
            if (desired.lengthSquared() > 0.0001) toward = desired.normalize();
        }
        boolean approaching = distance > 1.5 || allowClosePressure;
        boolean diagonalRetreat = state.movementMode == 5 || state.movementMode == 6;
        // Do not turn away and flee just because health is low. Keep combat movement
        // target-facing so the bot can still block, strafe, and return hits.
        boolean backpedaling = state.movementMode == 1 || diagonalRetreat;

        if (BotConfig.forBot(bot.getName().getString()).disengaging && serverTick < state.disengageUntil && state.movementTicks <= 0) {
            if (distance <= 3.5) {
                state.movementMode = 4;
                state.movementTicks = 2;
            } else if (distance <= 6.0 && RANDOM.nextFloat() < 0.20f) {
                state.movementMode = RANDOM.nextBoolean() ? 2 : 3;
                state.movementTicks = 3 + RANDOM.nextInt(4);
            }
        }

        if (state.positioningForBackstab) {
            // Straight forward toward the back of the shield user; no lateral or vertical steering.
            horizontal = toward.multiply(0.24);
            bot.setSprinting(true);
        } else if (state.jukeStep > 0 && (state.movementMode == 7 || state.movementMode == 8)) {
            int sign = state.movementMode == 7 ? -1 : 1;
            // At longer range, sell the bait with lateral movement and no forward
            // pressure. Once the opponent closes, allow a small diagonal re-entry.
            double forwardBait = distance > 4.0 ? 0.0 : 0.075;
            horizontal = toward.multiply(forwardBait).add(side.multiply(sign * 0.25));
            bot.setSprinting(false);
        } else if (state.jukeStep > 0 && state.movementMode == 9) {
            // Fake approach: deliberately slower than a real commit, especially at range.
            horizontal = toward.multiply(distance > 4.0 ? 0.12 : 0.22);
            bot.setSprinting(false);
        } else if (backpedaling) {
            horizontal = toward.multiply(diagonalRetreat ? -0.21 : -0.18);
            if (diagonalRetreat) {
                int sign = state.movementMode == 5 ? -1 : 1;
                horizontal = horizontal.add(side.multiply(sign * 0.19));
            }
            bot.setSprinting(shieldMoveMultiplier >= 1.0);
        } else if (approaching || closeCommit) {
            horizontal = toward.multiply(bot.isOnGround() ? (closeCommit ? 0.34 : 0.31) : 0.28);
            bot.setSprinting(shieldMoveMultiplier >= 1.0);
        } else {
            bot.setSprinting(false);
        }

        if (state.neutralStrafeTicks > 0 && distance >= 6.0 && distance <= 15.0 && !backpedaling) {
            horizontal = state.strafeNeutralTicks > 0 ? toward.multiply(0.20)
                : toward.multiply(0.20).add(side.multiply(state.neutralStrafeSign * 0.20));
        }
        if (state.movementMode == 4 && !closeCommit) {
            // W-tap stops movement except at point-blank range, where pressure continues.
            horizontal = Vec3d.ZERO;
        } else if (state.groundHitPause <= 0) {
            if (state.strafeNeutralTicks > 0) {
                // Briefly release sideways input before reversing A/D.
            } else if (!suppressStrafe && state.movementMode == 2) {
                horizontal = horizontal.add(side.multiply(-0.20));
            } else if (!suppressStrafe && state.movementMode == 3) {
                horizontal = horizontal.add(side.multiply(0.20));
            }
        }

        // Maintain roughly 1.5 blocks of separation in ordinary pressure.
        // Only a deliberate backstab/reposition or a finishing commit may close
        // that gap; a webbed target gets a little extra room.
        boolean targetWebbed = isCobwebbed(target);
        boolean targetShielding = target.isBlocking() || (target.isUsingItem()
            && !target.getActiveItem().isEmpty()
            && Registries.ITEM.getId(target.getActiveItem().getItem()).getPath().equals("shield"));
        boolean allowInsideGap = state.positioningForBackstab || state.backstabPositioned
            || state.positioningForSideHit || (target.getHealth() <= 4.0f && state.critChainActive)
            || targetShielding;
        if (!allowInsideGap) {
            double desiredGap = targetWebbed ? 1.8 : 1.5;
            if (distance < desiredGap) {
                Vec3d awayFromTarget = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
                if (awayFromTarget.lengthSquared() > 0.0001) awayFromTarget = awayFromTarget.normalize();
                horizontal = awayFromTarget.multiply(distance < desiredGap - 0.30 ? 0.22 : 0.12);
                bot.setSprinting(shieldMoveMultiplier >= 1.0);
            } else if (distance <= desiredGap + 0.10 && horizontal.dotProduct(toward) > 0.0) {
                horizontal = Vec3d.ZERO;
            }
        }
        if (suppressStrafe && distance >= 3.0) {
            horizontal = toward.multiply(horizontal.dotProduct(toward));
        }
        // When multiple bots focus one opponent, give them deterministic opposite
        // lanes instead of stacking in the same collision box.
        int flankSign = flankSignFor(bot, target);
        if (flankSign != 0 && distance >= 3.2 && distance <= 12.0) {
            horizontal = horizontal.add(side.multiply(flankSign * 0.15));
        }

        // Accelerate toward the desired movement instead of replacing velocity every tick.
        // Preserve incoming knockback and add a visible ramp-up/ramp-down.
        double speedEffectMultiplier = 1.0;
        if (bot.hasStatusEffect(StatusEffects.SPEED)) {
            speedEffectMultiplier += 0.20 * (bot.getStatusEffect(StatusEffects.SPEED).getAmplifier() + 1);
        }
        horizontal = horizontal.multiply(shieldMoveMultiplier * speedEffectMultiplier);
        // Direct velocity steering bypasses part of vanilla movement-speed scaling,
        // so explicitly carry the active Speed effect into both the desired vector
        // and its cap. Keep shield slowdown independent.
        double maxHorizontal = (backpedaling ? 0.35 : 0.40)
            * shieldMoveMultiplier * speedEffectMultiplier;
        if (horizontal.lengthSquared() > maxHorizontal * maxHorizontal) {
            horizontal = horizontal.normalize().multiply(maxHorizontal);
        }
        Vec3d current = new Vec3d(bot.getVelocity().x, 0.0, bot.getVelocity().z);
        Vec3d change = horizontal.subtract(current);
        double acceleration = bot.isOnGround() ? 0.14 : 0.085;
        if (change.lengthSquared() > acceleration * acceleration) {
            change = change.normalize().multiply(acceleration);
        }
        Vec3d next = current.add(change);
        // Recheck the actual short movement segment before applying it. A cobweb
        // in either the feet or head space cancels this movement decision; the
        // next AI tick can choose a different direction after the world is re-read.
        if (isCobwebInMovementPath(bot, next)) {
            next = Vec3d.ZERO;
            state.movementMode = 0;
            state.movementTicks = 0;
            state.jukeStep = 0;
            state.neutralStrafeTicks = 0;
            state.repositionSequence = false;
            state.positioningForSideHit = false;
            state.positioningForBackstab = false;
            bot.setSprinting(false);
        }
        // All ordinary combat movement (including backpedal, retreat, and strafe)
        // is checked against the actual destination before velocity is committed.
        next = chooseSafeCombatVelocity(bot, next);
        if (next == null) {
            next = Vec3d.ZERO;
            state.movementMode = 0;
            state.movementTicks = 0;
            state.jukeStep = 0;
            state.neutralStrafeTicks = 0;
            state.repositionSequence = false;
            bot.setSprinting(false);
        }
        // Do not clamp the resulting velocity: that would erase real knockback.
        // The AI target is capped above, while vanilla physics is allowed to carry KB momentum.
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setVelocity(next.x, bot.getVelocity().y, next.z);

        // Sprint only on the bot while grounded; falling-sprint technique can preserve it in air.
        // Sprint on every grounded movement tick, including while a crit jump is pending.
        // The attack loop above is responsible for the brief falling-only release window.
        bot.setSprinting(shieldMoveMultiplier >= 1.0 && (bot.isOnGround()
            || (BotConfig.forBot(bot.getName().getString()).fallingSprintHitTech && bot.getVelocity().y < 0.0)));
    }

    private static boolean tickWindchargeHeal(ServerPlayerEntity bot, LivingEntity target, State state) {
        // Never start or continue a healing launch while an offensive mace combo is committed.
        if (MaceController.isComboActive(bot) || bot.getMainHandStack().isOf(Items.MACE)) return false;
        // A prior temporary aim miss must never suppress reacquiring the opponent
        // during or immediately after an active wind-charge sequence.
        if (state.windHealPhase > 0 || state.windChargeAttackPending) state.aimDisabledTicks = 0;
        // Wind charges are never used while the bot is trapped in a cobweb.
        if (isCobwebbed(bot)) {
            if (state.windHealPhase > 0) finishWindchargeHeal(bot, state);
            state.windChargeAttackPending = false;
            return false;
        }

        if (state.windHealPhase == 0) {
            double distance = Math.sqrt(bot.squaredDistanceTo(target));
            boolean needsFood = shouldEatBeforeWindcharge(bot, target, state, distance);
            boolean lowArmor = hasArmorPieceAtOrBelowDurability(bot, 0.20);
            boolean opponentEatingForGamble = target.isUsingItem() && !target.getActiveItem().isEmpty()
                && isFoodItem(Registries.ITEM.getId(target.getActiveItem().getItem()).getPath());
            // Never suppress an actual Smart survival heal for the low-health
            // gamble; food use is more valuable than waiting for the opponent.
            boolean smartGambleWait = false;
            // Healing launches are a separate, more reliable action than offensive
            // wind-charge-away attacks. If food is needed, prefer a vertical launch.
            boolean smartForceEat = isSmart(bot) && state.smartForceWindHealEat
                && hasFoodInInventory(bot) && !state.smartOffensiveDisengage && !smartGambleWait;
            boolean preEatCharge = (needsFood || smartForceEat) && hasWindChargeInInventory(bot)
                && serverTick >= state.nextWindchargeHealTick && !state.smartOffensiveDisengage;
            boolean comboCharge = state.windChargeAttackPending
                && distance <= (isSmart(bot) && state.smartOffensiveDisengage ? 6.0 : 4.0)
                && !isCobwebbed(target) && target.getHealth() > bot.getHealth()
                && hasWindChargeInInventory(bot);
            boolean spacingCharge = !needsFood && distance >= 3.1 && distance <= 4.0
                && target.getHealth() > bot.getHealth()
                && serverTick >= state.nextWindchargeAttackTick && !isCobwebbed(target)
                && hasWindChargeInInventory(bot) && RANDOM.nextFloat() < (lowArmor ? 0.035f : 0.012f);

            if (!preEatCharge && !comboCharge && !spacingCharge) return false;
            int chargeSlot = findWindChargeSlot(bot);
            if (chargeSlot < 0) return false;

            state.windHealPreviousSlot = bot.getInventory().getSelectedSlot();
            state.windHealPreviousPitch = bot.getPitch();
            state.windHealSourceSlot = chargeSlot;
            state.windHealChargeWasSwapped = chargeSlot >= 9;
            if (state.windHealChargeWasSwapped) {
                bot.getInventory().swapSlotWithHotbar(chargeSlot);
                chargeSlot = state.windHealPreviousSlot;
            }
            state.windHealSlot = chargeSlot;
            state.windHealThenEat = preEatCharge;
            if (preEatCharge && isSmart(bot)) {
                state.smartWindHealCloseRange = distance <= 3.0;
                state.smartForceWindHealEat = false;
            }
            state.windHealGroundEatUsed = false;
            state.windChargeAttackPending = false;
            if (preEatCharge && bot.isTouchingWater()) {
                BlockPos floor = findNearbyWaterFloor(bot);
                double floorDistance = floor == null ? Double.POSITIVE_INFINITY : bot.getY() - (floor.getY() + 1.0);
                // At three hearts or less, do not spend precious time reaching a deep floor.
                if (floor == null || (bot.getHealth() <= 6.0f && floorDistance >= 6.0)) {
                    if (state.windHealChargeWasSwapped && state.windHealSourceSlot >= 9) {
                        bot.getInventory().swapSlotWithHotbar(state.windHealSourceSlot);
                    }
                    bot.getInventory().setSelectedSlot(state.windHealPreviousSlot);
                    state.windHealSlot = -1;
                    state.windHealSourceSlot = -1;
                    state.windHealChargeWasSwapped = false;
                    state.windHealThenEat = false;
                    return false;
                }
                state.windHealWaterFloor = floor;
                state.nextWindchargeHealTick = serverTick + 20;
                bot.getInventory().setSelectedSlot(chargeSlot);
                state.windHealPhase = 5;
                state.windHealTicks = 0;
                return true;
            }
            if (preEatCharge) {
                state.nextWindchargeHealTick = serverTick + 20;
            } else {
                state.nextWindchargeAttackTick = serverTick + (lowArmor ? 24 : 60);
            }
            bot.getInventory().setSelectedSlot(chargeSlot);
            bot.setYaw(yawToTarget(bot, target));
            bot.setHeadYaw(bot.getYaw());
            bot.setPitch(preEatCharge ? 85.0f : pitchToTargetFeet(bot, target));
            runBotPlayerCommand(bot, "hotbar " + (chargeSlot + 1));
            state.windHealPhase = 1;
            state.windHealTicks = 1;
            return true;
        }

        if (state.windHealPhase == 1) {
            bot.getInventory().setSelectedSlot(state.windHealSlot);
            if (state.windHealThenEat) {
                // Land healing retreat: body faces the escape lane, head looks back at
                // the opponent, and ordinary combat aim never runs during this sequence.
                moveForwardLookingBack(bot, target);
                // Healing windcharges must launch vertically to boost the bot;
                // aiming at the opponent here made the charge fly forward and miss.
                bot.setPitch(85.0f);
                bot.setHeadYaw(bot.getYaw());
                if (--state.windHealTicks <= 0) {
                    if (bot.isOnGround()) bot.jump();
                    runBotPlayerCommand(bot, "use once");
                    state.windHealPhase = 2;
                    state.windHealTicks = 2;
                }
            } else {
                bot.setYaw(yawToTarget(bot, target));
                bot.setHeadYaw(bot.getYaw());
                bot.setPitch(pitchToTargetFeet(bot, target));
                if (--state.windHealTicks <= 0) {
                    runBotPlayerCommand(bot, "use once");
                    state.windHealPhase = 2;
                    state.windHealTicks = 2;
                }
            }
            return true;
        }

        if (state.windHealPhase == 5) {
            bot.getInventory().setSelectedSlot(state.windHealSlot);
            if (isCobwebbed(bot) || state.windHealWaterFloor == null) {
                finishWindchargeHeal(bot, state);
                return false;
            }
            if (!moveDiagonallyTowardWaterFloor(bot, state.windHealWaterFloor)) {
                double horizontalFloorDistance = Math.sqrt(
                    Math.pow(bot.getX() - (state.windHealWaterFloor.getX() + 0.5), 2.0)
                        + Math.pow(bot.getZ() - (state.windHealWaterFloor.getZ() + 0.5), 2.0));
                if (bot.isOnGround() || (bot.getY() <= state.windHealWaterFloor.getY() + 1.25
                    && horizontalFloorDistance <= 1.5)) {
                    bot.setPitch(90.0f);
                    bot.setHeadYaw(bot.getYaw());
                    bot.jump();
                    runBotPlayerCommand(bot, "use once");
                    state.windHealPhase = 6;
                    state.windHealTicks = 2;
                }
            }
            return true;
        }

        if (state.windHealPhase == 6) {
            bot.getInventory().setSelectedSlot(state.windHealSlot);
            if (--state.windHealTicks > 0) return true;
            state.windHealFoodUsesRemaining = isSmart(bot) ? 1 + RANDOM.nextInt(4) : 1 + RANDOM.nextInt(3);
            state.windHealPhase = 3;
            return true;
        }

        if (state.windHealPhase == 2) {
            bot.getInventory().setSelectedSlot(state.windHealSlot);
            if (state.windHealThenEat && !bot.isTouchingWater()) moveForwardLookingBack(bot, target);
            if (--state.windHealTicks > 0) return true;
            bot.setPitch(state.windHealPreviousPitch);
            if (!state.windHealThenEat) {
                boolean followWithSmartHeal = isSmart(bot) && state.smartOffensiveDisengage;
                finishWindchargeHeal(bot, state);
                if (followWithSmartHeal) {
                    state.smartOffensiveDisengage = false;
                    state.smartForceWindHealEat = true;
                    state.windChargeAttackPending = true;
                }
                return false;
            }
            state.windHealFoodUsesRemaining = isSmart(bot) ? 1 + RANDOM.nextInt(4) : 1 + RANDOM.nextInt(2);
            state.windHealPhase = 3;
            return true;
        }

        if (state.windHealPhase == 3) {
            if (isSmart(bot) && state.smartWindHealCloseRange
                && (bot.getHealth() >= 17.0f || bot.getHungerManager().getFoodLevel() >= 20)) {
                finishWindchargeHeal(bot, state);
                return false;
            }
            if (bot.isUsingItem()) {
                if (bot.isTouchingWater()) moveUnderwaterForwardDown(bot);
                else moveForwardLookingBack(bot, target);
                return true;
            }
            int foodSlot = -1;
            for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
                ItemStack stack = bot.getInventory().getStack(slot);
                if (!stack.isEmpty() && isFoodItem(Registries.ITEM.getId(stack.getItem()).getPath())) {
                    foodSlot = slot;
                    break;
                }
            }
            if (foodSlot < 0 || state.windHealFoodUsesRemaining <= 0) {
                double distance = Math.sqrt(bot.squaredDistanceTo(target));
                boolean stillNeedsFood = shouldEatBeforeWindcharge(bot, target, state, distance);
                // If the launch sequence lands before the bot is satisfied, allow
                // one final grounded meal instead of abandoning the heal immediately.
                if (foodSlot >= 0 && bot.isOnGround() && !state.windHealGroundEatUsed && stillNeedsFood) {
                    state.windHealGroundEatUsed = true;
                    state.windHealFoodUsesRemaining = 1;
                } else {
                    finishWindchargeHeal(bot, state);
                    return false;
                }
            }
            int previousFoodSlot = bot.getInventory().getSelectedSlot();
            int sourceFoodSlot = foodSlot;
            boolean swappedFood = foodSlot >= 9;
            if (swappedFood) {
                bot.getInventory().swapSlotWithHotbar(foodSlot);
                foodSlot = previousFoodSlot;
            }
            state.windHealFoodSlot = foodSlot;
            state.windHealFoodPreviousSlot = previousFoodSlot;
            state.windHealFoodSourceSlot = sourceFoodSlot;
            state.windHealFoodWasSwapped = swappedFood;
            bot.getInventory().setSelectedSlot(foodSlot);
            var foodResult = bot.interactionManager.interactItem(bot, bot.getEntityWorld(), bot.getMainHandStack(), Hand.MAIN_HAND);
            if (foodResult.isAccepted()) {
                state.windHealFoodUsesRemaining--;
                state.windHealPhase = 4;
                if (bot.isTouchingWater()) moveUnderwaterForwardDown(bot);
                else moveForwardLookingBack(bot, target);
                return true;
            }
            restoreWindHealFoodSlot(bot, state);
            finishWindchargeHeal(bot, state);
            return false;
        }

        if (state.windHealPhase == 4) {
            if (bot.isUsingItem()) {
                moveBackwardWhileEating(bot, target);
                return true;
            }
            restoreWindHealFoodSlot(bot, state);
            state.windHealPhase = 3;
            return true;
        }
        finishWindchargeHeal(bot, state);
        return false;
    }

    private static boolean shouldEatBeforeWindcharge(ServerPlayerEntity bot, LivingEntity target, State state, double distance) {
        if (MaceController.isComboActive(bot) || bot.getMainHandStack().isOf(Items.MACE)) return false;
        if (bot.getHungerManager().getFoodLevel() >= 20 || !hasFoodInInventory(bot)) return false;
        boolean opponentEating = target.isUsingItem() && !target.getActiveItem().isEmpty()
            && isFoodItem(Registries.ITEM.getId(target.getActiveItem().getItem()).getPath());
        int opponentsWithinFive = countNearbyOpponents(bot, 5.0);
        int opponentsWithinFour = countNearbyOpponents(bot, 4.0);
        boolean armorDisadvantageEat = state.armorDisadvantageMode
            && serverTick >= state.nextArmorEatTick
            && state.hitsTaken.size() - state.armorEatHitBaseline >= state.armorEatHitThreshold;
        return distance >= 6.0 || (opponentEating && bot.getHealth() < target.getHealth())
            || bot.getHealth() <= 8.0f
            || (bot.getHealth() <= 10.0f && opponentsWithinFour >= 2)
            || armorDisadvantageEat;
    }

    private static float getWindchargeEatChance(ServerPlayerEntity bot) {
        double lowestRemaining = 1.0;
        for (net.minecraft.entity.EquipmentSlot slot : new net.minecraft.entity.EquipmentSlot[] {
            net.minecraft.entity.EquipmentSlot.HEAD, net.minecraft.entity.EquipmentSlot.CHEST,
            net.minecraft.entity.EquipmentSlot.LEGS, net.minecraft.entity.EquipmentSlot.FEET
        }) {
            ItemStack armor = bot.getEquippedStack(slot);
            if (armor.isEmpty() || !armor.isDamageable()) continue;
            double remaining = (double) (armor.getMaxDamage() - armor.getDamage()) / armor.getMaxDamage();
            lowestRemaining = Math.min(lowestRemaining, remaining);
        }
        return (float) Math.max(0.08, 0.45 * (1.0 - lowestRemaining));
    }

    private static boolean hasArmorPieceAtOrBelowDurability(ServerPlayerEntity bot, double threshold) {
        for (net.minecraft.entity.EquipmentSlot slot : new net.minecraft.entity.EquipmentSlot[] {
            net.minecraft.entity.EquipmentSlot.HEAD, net.minecraft.entity.EquipmentSlot.CHEST,
            net.minecraft.entity.EquipmentSlot.LEGS, net.minecraft.entity.EquipmentSlot.FEET
        }) {
            ItemStack armor = bot.getEquippedStack(slot);
            if (armor.isEmpty() || !armor.isDamageable()) continue;
            double remaining = (double) (armor.getMaxDamage() - armor.getDamage()) / armor.getMaxDamage();
            if (remaining <= threshold) return true;
        }
        return false;
    }

    private static boolean hasWindChargeInInventory(ServerPlayerEntity bot) {
        return findWindChargeSlot(bot) >= 0;
    }

    private static int findWindChargeSlot(ServerPlayerEntity bot) {
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            if (bot.getInventory().getStack(slot).isOf(Items.WIND_CHARGE)) return slot;
        }
        return -1;
    }

    private static float yawToTarget(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d delta = target.getEyePos().subtract(bot.getEyePos());
        return (float) (Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90.0);
    }

    /** Aim offensive wind charges at the opponent's feet to launch them away. */
    private static float pitchToTargetFeet(ServerPlayerEntity bot, LivingEntity target) {
        double dx = target.getX() - bot.getX();
        double dz = target.getZ() - bot.getZ();
        double dy = target.getY() + 0.10 - bot.getEyeY();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        return (float) -Math.toDegrees(Math.atan2(dy, horizontal));
    }

    private static float pitchToTarget(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d delta = target.getEyePos().subtract(bot.getEyePos());
        double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
        return (float) -Math.toDegrees(Math.atan2(delta.y, horizontal));
    }

    private static void runBotPlayerCommand(ServerPlayerEntity bot, String action) {
        ServerWorld world = (ServerWorld) bot.getEntityWorld();
        try {
            world.getServer().getCommandManager().getDispatcher().execute(
                "player " + bot.getName().getString() + " " + action,
                world.getServer().getCommandSource()
            );
        } catch (CommandSyntaxException exception) {
            LOGGER.log(Level.WARNING, "Failed to run player command for bot "
                + bot.getName().getString() + ": " + action, exception);
        }
    }

    private static void restoreWindHealFoodSlot(ServerPlayerEntity bot, State state) {
        if (state.windHealFoodWasSwapped && state.windHealFoodSourceSlot >= 9
            && state.windHealFoodSourceSlot < bot.getInventory().size()) {
            bot.getInventory().swapSlotWithHotbar(state.windHealFoodSourceSlot);
        }
        if (state.windHealFoodPreviousSlot >= 0) {
            bot.getInventory().setSelectedSlot(state.windHealFoodPreviousSlot);
        }
        state.windHealFoodPreviousSlot = -1;
        state.windHealFoodSourceSlot = -1;
        state.windHealFoodWasSwapped = false;
        state.windHealFoodSlot = -1;
    }

    private static void finishWindchargeHeal(ServerPlayerEntity bot, State state) {
        state.aimDisabledTicks = 0;
        restoreWindHealFoodSlot(bot, state);
        if (state.windHealChargeWasSwapped && state.windHealSourceSlot >= 9
            && state.windHealSourceSlot < bot.getInventory().size()) {
            bot.getInventory().swapSlotWithHotbar(state.windHealSourceSlot);
        }
        if (state.windHealPreviousSlot >= 0) {
            bot.getInventory().setSelectedSlot(Math.max(0, Math.min(8, state.windHealPreviousSlot)));
        }
        bot.setPitch(state.windHealPreviousPitch);
        state.windHealPhase = 0;
        state.windHealWaterFloor = null;
        state.windHealSlot = -1;
        state.windHealSourceSlot = -1;
        state.windHealChargeWasSwapped = false;
        state.windHealThenEat = false;
        state.windHealFoodSlot = -1;
        state.windHealTicks = 0;
        state.windHealFoodUsesRemaining = 0;
    }

    private static boolean updateAutoPotions(ServerPlayerEntity bot, State state, LivingEntity target,
                                               double distance, BotConfig config) {
        // A pressure-plated opponent is a damage window, not a utility window.
        // Cancel an unfinished splash sequence and keep the combat weapon selected.
        if (isStandingOnPressurePlate(target)) {
            if (state.potionPhase > 0) finishSplashPotion(bot, state);
            return false;
        }
        // Potion use is a short, owned sequence: equip first, aim down for a full tick,
        // throw on the next tick, then restore any displaced inventory item.
        if (state.potionPhase == 1) {
            bot.getInventory().setSelectedSlot(state.potionHotbarSlot);
            bot.setPitch(90.0f);
            bot.setHeadYaw(bot.getYaw());
            if (serverTick >= state.potionActionTick) {
                runBotPlayerCommand(bot, "use once");
                state.potionPhase = 2;
                state.potionActionTick = serverTick + 1;
            }
            return true;
        }
        if (state.potionPhase == 2) {
            if (serverTick < state.potionActionTick) return true;
            finishSplashPotion(bot, state);
            return false;
        }
        if (!config.autoPotsEnabled || serverTick < state.nextAutoPotionTick
            || bot.isUsingItem() || state.autoEating || hasExternalPriorityAction(bot)) return false;
        state.nextAutoPotionTick = serverTick + 10;

        // Healing potions are reserved for a bot missing armor and close to defeat.
        // If the opponent is webbed, let the food routine handle recovery instead.
        if (isMissingArmor(bot) && bot.getHealth() <= 6.0f && distance <= 4.0 && !isCobwebbed(target)) {
            int healingSlot = findPotionSlot(bot, true);
            if (healingSlot >= 0) return throwSplashPotion(bot, state, healingSlot);
        }

        for (int slot = 0; slot < bot.getInventory().size(); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty() || !stack.isOf(Items.SPLASH_POTION)) continue;
            PotionContentsComponent contents = stack.get(DataComponentTypes.POTION_CONTENTS);
            if (contents == null) continue;
            boolean hasBeneficialEffect = false;
            boolean effectMissing = false;
            for (StatusEffectInstance effect : contents.getEffects()) {
                if (!effect.getEffectType().value().isBeneficial()) continue;
                hasBeneficialEffect = true;
                if (!bot.hasStatusEffect(effect.getEffectType())) effectMissing = true;
            }
            if (hasBeneficialEffect && effectMissing) return throwSplashPotion(bot, state, slot);
        }
        return false;
    }

    private static int findPotionSlot(ServerPlayerEntity bot, boolean healingOnly) {
        for (int slot = 0; slot < bot.getInventory().size(); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty() || !stack.isOf(Items.SPLASH_POTION)) continue;
            PotionContentsComponent contents = stack.get(DataComponentTypes.POTION_CONTENTS);
            if (contents == null) continue;
            for (StatusEffectInstance effect : contents.getEffects()) {
                if (healingOnly && effect.getEffectType().equals(StatusEffects.INSTANT_HEALTH)) return slot;
            }
        }
        return -1;
    }

    private static boolean throwSplashPotion(ServerPlayerEntity bot, State state, int sourceSlot) {
        var inventory = bot.getInventory();
        if (sourceSlot < 0 || sourceSlot >= inventory.size()) return false;
        int previousSelected = inventory.getSelectedSlot();
        int hotbarSlot = sourceSlot;
        boolean swapped = sourceSlot >= 9;
        if (swapped) {
            int temporarySlot = -1;
            // Prefer an empty slot; otherwise borrow a genuinely expendable utility slot.
            for (int slot = 0; slot < 9; slot++) {
                if (inventory.getStack(slot).isEmpty()) { temporarySlot = slot; break; }
            }
            if (temporarySlot < 0) {
                for (int slot = 0; slot < 9; slot++) {
                    if (slot == previousSelected) continue;
                    ItemStack candidate = inventory.getStack(slot);
                    if (candidate.isEmpty()) { temporarySlot = slot; break; }
                    String id = Registries.ITEM.getId(candidate.getItem()).getPath();
                    if (id.equals("dirt") || id.equals("cobblestone") || id.equals("stone")
                        || id.equals("experience_bottle") || id.equals("torch") || id.equals("arrow")
                        || id.equals("oak_log") || id.equals("stick")) { temporarySlot = slot; break; }
                }
            }
            // Last resort: borrow the currently selected slot, but preserve and restore its contents.
            if (temporarySlot < 0) temporarySlot = previousSelected;
            inventory.setSelectedSlot(temporarySlot);
            inventory.swapSlotWithHotbar(sourceSlot);
            hotbarSlot = temporarySlot;
        }

        state.potionPreviousSlot = previousSelected;
        state.potionHotbarSlot = hotbarSlot;
        state.potionSourceSlot = sourceSlot;
        state.potionWasSwapped = swapped;
        state.potionPreviousPitch = bot.getPitch();
        state.potionPhase = 1;
        state.potionActionTick = serverTick + 1;

        inventory.setSelectedSlot(hotbarSlot);
        bot.setPitch(90.0f);
        bot.setHeadYaw(bot.getYaw());
        runBotPlayerCommand(bot, "hotbar " + (hotbarSlot + 1));
        return true;
    }

    private static void finishSplashPotion(ServerPlayerEntity bot, State state) {
        var inventory = bot.getInventory();
        if (state.potionWasSwapped && state.potionSourceSlot >= 9
            && state.potionSourceSlot < inventory.size()) {
            inventory.swapSlotWithHotbar(state.potionSourceSlot);
        }
        inventory.setSelectedSlot(Math.max(0, Math.min(8, state.potionPreviousSlot)));
        inventory.markDirty();
        bot.setPitch(state.potionPreviousPitch);
        bot.setHeadYaw(bot.getYaw());
        state.potionPhase = 0;
        state.potionSourceSlot = -1;
        state.potionHotbarSlot = -1;
        state.potionPreviousSlot = -1;
        state.potionWasSwapped = false;
        state.potionActionTick = 0L;
    }

    private static boolean hasIntactHelmet(LivingEntity entity) {
        ItemStack helmet = entity.getEquippedStack(net.minecraft.entity.EquipmentSlot.HEAD);
        return !helmet.isEmpty() && (!helmet.isDamageable() || helmet.getDamage() < helmet.getMaxDamage());
    }

    private static boolean isMissingArmor(LivingEntity entity) {
        for (net.minecraft.entity.EquipmentSlot slot : new net.minecraft.entity.EquipmentSlot[] {
            net.minecraft.entity.EquipmentSlot.HEAD, net.minecraft.entity.EquipmentSlot.CHEST,
            net.minecraft.entity.EquipmentSlot.LEGS, net.minecraft.entity.EquipmentSlot.FEET
        }) {
            if (entity.getEquippedStack(slot).isEmpty()) return true;
        }
        return false;
    }

    private static void updateAutoEat(ServerPlayerEntity bot, State state, LivingEntity target, double distance) {
        ItemStack active = bot.getActiveItem();
        boolean opponentEating = target.isUsingItem() && !target.getActiveItem().isEmpty()
            && isFoodItem(Registries.ITEM.getId(target.getActiveItem().getItem()).getPath());
        int opponentsWithinFive = countNearbyOpponents(bot, 5.0);
        int opponentsWithinFour = countNearbyOpponents(bot, 4.0);
        boolean crowded = opponentsWithinFive >= 2;
        boolean botOrTargetWebbed = isCobwebbed(target) || isCobwebbed(bot);
        // Six blocks was not a reliable safe window: a sprinting opponent could
        // close the gap while the bot stood still eating. Start ordinary meals
        // farther out, unless the opponent is also eating or the bot is critical.
        boolean eatAtDistance = distance >= 8.0;
        boolean eatWithLowerHealth = opponentEating && bot.getHealth() < target.getHealth();
        boolean emergencyEat = bot.getHealth() <= 8.0f;
        boolean webbedTargetEmergencyEat = botOrTargetWebbed
            && bot.getHealth() <= 8.0f && hasFoodInInventory(bot);
        boolean crowdedEmergencyEat = bot.getHealth() <= 10.0f && opponentsWithinFour >= 2;
        boolean armorDisadvantageEat = state.armorDisadvantageMode
            && serverTick >= state.nextArmorEatTick
            && state.hitsTaken.size() - state.armorEatHitBaseline >= state.armorEatHitThreshold;
        // Shared eating rules across Easy, Medium, Hard and Smart. Difficulty
        // changes how the bot creates a safe eating window, never whether it
        // recognizes a survival need.
        boolean goldenAppleReady = bot.getHealth() <= 14.0f && hasGoldenAppleInInventory(bot)
            && (distance >= 6.0 || opponentEating || botOrTargetWebbed || bot.getHealth() <= 8.0f);
        boolean needsToEat = !isCobwebbed(bot)
            && (((eatAtDistance || eatWithLowerHealth || emergencyEat
                || webbedTargetEmergencyEat || crowdedEmergencyEat || armorDisadvantageEat)
                && bot.getHungerManager().getFoodLevel() < 20)
            || goldenAppleReady);
        // Smart's low-health gamble: when both fighters are at five hearts or less
        // and within one heart of each other, hold food until the opponent finishes
        // healing. If that opponent is eating from six blocks away, heal concurrently.
        // Smart must not sit on food while critically injured waiting for a
        // speculative equal-health gamble. Survival takes priority over that feint.
        if (isSmart(bot) && !isCobwebbed(bot) && bot.getHungerManager().getFoodLevel() < 20
            && bot.getHealth() <= 14.0f && hasFoodInInventory(bot)
            && (distance >= 6.0 || opponentEating || botOrTargetWebbed || bot.getHealth() <= 8.0f)) {
            needsToEat = true;
        }

        if (bot.isTouchingWater() && needsToEat && hasFoodInInventory(bot) && !bot.isUsingItem()) {
            if (!state.underwaterEatPreparing) {
                state.underwaterEatPreparing = true;
                state.underwaterEatPrepTicks = 20;
                state.underwaterEatPreviousPitch = bot.getPitch();
            }
            if (state.underwaterEatPrepTicks > 0) {
                state.underwaterEatPrepTicks--;
                moveUnderwaterForwardDown(bot);
                if (state.underwaterEatPrepTicks > 0) return;
            }
            state.underwaterEatPreparing = false;
            bot.setPitch(state.underwaterEatPreviousPitch);
        } else if (!bot.isTouchingWater()) {
            state.underwaterEatPreparing = false;
            state.underwaterEatPrepTicks = 0;
        }

        if (bot.isUsingItem() && !active.isEmpty() && isFoodItem(Registries.ITEM.getId(active.getItem()).getPath())) {
            if (!state.autoEating) {
                state.autoEating = true;
                state.autoEatUsesRemaining = bot.isTouchingWater()
                    ? (bot.getHealth() <= 6.0f ? 3 : bot.getHealth() <= 12.0f ? 2 : 1)
                    : (crowded ? 2 + RANDOM.nextInt(2) : 1);
            }
            if (bot.isTouchingWater()) moveUnderwaterForwardDown(bot);
            else moveWhileEating(bot, target, distance);
            state.autoEatWasUsing = true;
            if (state.armorDisadvantageMode) {
                state.armorEatHitBaseline = state.hitsTaken.size();
                state.armorEatHitThreshold = 1 + RANDOM.nextInt(3);
                state.nextArmorEatTick = serverTick + 20;
            }
            bot.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 3, 1, true, false, true));
            return;
        }

        if (state.autoEating && state.autoEatWasUsing) {
            state.autoEatWasUsing = false;
            state.autoEatUsesRemaining--;
            restoreAutoEatSelection(bot, state);
        }

        // Eating has priority over shield uptime at every difficulty.
        if (needsToEat && state.botShielding) {
            bot.clearActiveItem();
            state.botShielding = false;
            state.botShieldLockTicks = 0;
        }

        if (state.autoEating) {
            if (state.autoEatUsesRemaining > 0
                && (bot.getHungerManager().getFoodLevel() < 20 || goldenAppleReady)
                && startAutoEatUse(bot, state)) {
                bot.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 3, 1, true, false, true));
                return;
            }
            state.autoEating = false;
            state.autoEatUsesRemaining = 0;
            restoreAutoEatSelection(bot, state);
        }

        if (!needsToEat || bot.isUsingItem()) return;
        state.autoEating = true;
        state.autoEatUsesRemaining = bot.isTouchingWater()
            ? (bot.getHealth() <= 6.0f ? 3 : bot.getHealth() <= 12.0f ? 2 : 1)
            : (crowded ? 2 + RANDOM.nextInt(2) : 1);
        if (startAutoEatUse(bot, state)) {
            bot.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 3, 1, true, false, true));
        } else {
            state.autoEating = false;
            state.autoEatUsesRemaining = 0;
        }
    }

    /** Keep the bot mobile during food use instead of freezing in place for the entire eat animation. */
    private static void moveWhileEating(ServerPlayerEntity bot, LivingEntity target, double distance) {
        if (target == null || !target.isAlive() || bot.isTouchingWater() || bot.isClimbing()) return;
        Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        if (toward.lengthSquared() < 1.0E-5) return;
        toward = toward.normalize();
        Vec3d desired;
        if (distance > 5.5) {
            desired = toward.multiply(0.18);
        } else {
            double sign = RANDOM.nextBoolean() ? 1.0 : -1.0;
            desired = new Vec3d(-toward.z * sign, 0.0, toward.x * sign).multiply(0.15);
        }
        Vec3d safe = chooseSafeCombatVelocity(bot, desired);
        if (safe == null || safe.lengthSquared() < 1.0E-5) {
            // If the preferred strafe/advance lane is blocked, never stand still
            // with food in hand: fall back to a backward retreat and repeated hops.
            moveBackwardWhileEating(bot, target);
            return;
        }
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        bot.setVelocity(safe.x, bot.getVelocity().y, safe.z);
    }

    private static boolean startAutoEatUse(ServerPlayerEntity bot, State state) {
        var inventory = bot.getInventory();
        int foodSlot = -1;
        // At full hunger, ordinary food cannot start. Prefer a golden apple when
        // the health-based rule has explicitly requested a healing item.
        if (bot.getHealth() <= 14.0f) {
            for (int slot = 0; slot < Math.min(36, inventory.size()); slot++) {
                ItemStack stack = inventory.getStack(slot);
                if (stack.isOf(Items.ENCHANTED_GOLDEN_APPLE) || stack.isOf(Items.GOLDEN_APPLE)) {
                    foodSlot = slot;
                    break;
                }
            }
        }
        if (foodSlot < 0) {
            for (int slot = 0; slot < Math.min(36, inventory.size()); slot++) {
                ItemStack stack = inventory.getStack(slot);
                if (!stack.isEmpty() && isFoodItem(Registries.ITEM.getId(stack.getItem()).getPath())) {
                    foodSlot = slot;
                    break;
                }
            }
        }
        if (foodSlot < 0) return false;
        int previous = inventory.getSelectedSlot();
        int source = foodSlot;
        boolean swapped = foodSlot >= 9;
        if (swapped) {
            inventory.swapSlotWithHotbar(foodSlot);
            foodSlot = previous;
        }
        inventory.setSelectedSlot(foodSlot);
        // Preserve the normal item-use callback first, then verify that the
        // player actually entered the matching eating state. If the interaction
        // was accepted without starting use, explicitly start the held hand rather
        // than leaving the bot visibly holding an inert golden apple.
        ItemStack foodStack = inventory.getStack(foodSlot);
        bot.interactionManager.interactItem(bot, bot.getEntityWorld(), foodStack, Hand.MAIN_HAND);
        if (!bot.isUsingItem() || !bot.getActiveItem().isOf(foodStack.getItem())) {
            if (bot.isUsingItem()) bot.clearActiveItem();
            bot.setCurrentHand(Hand.MAIN_HAND);
        }
        if (!bot.isUsingItem() || !bot.getActiveItem().isOf(foodStack.getItem())) {
            if (swapped) inventory.swapSlotWithHotbar(source);
            inventory.setSelectedSlot(previous);
            return false;
        }
        state.autoEatPreviousSlot = previous;
        state.autoEatSourceSlot = source;
        state.autoEatWasSwapped = swapped;
        state.autoEatWasUsing = true;
        return true;
    }

    private static void restoreAutoEatSelection(ServerPlayerEntity bot, State state) {
        if (state.autoEatWasSwapped && state.autoEatSourceSlot >= 9
            && state.autoEatSourceSlot < bot.getInventory().size()) {
            bot.getInventory().swapSlotWithHotbar(state.autoEatSourceSlot);
        }
        if (state.autoEatPreviousSlot >= 0) bot.getInventory().setSelectedSlot(state.autoEatPreviousSlot);
        state.autoEatPreviousSlot = -1;
        state.autoEatSourceSlot = -1;
        state.autoEatWasSwapped = false;
    }

    /**
     * Reject a horizontal movement vector if the next body position collides or
     * has no supporting floor. When blocked, try both sides and a short reverse
     * lane instead of repeatedly pushing the bot into the same wall/corner.
     */
    /** Water movement must allow fluid-filled feet/head cells; the land-only safety
     * probe rejects every water block and therefore returned null for every swim step. */
    private static Vec3d chooseSafeWaterVelocity(ServerPlayerEntity bot, Vec3d desired) {
        if (desired == null || desired.lengthSquared() < 1.0E-7) return Vec3d.ZERO;
        Vec3d direction = new Vec3d(desired.x, 0.0, desired.z);
        if (direction.lengthSquared() < 1.0E-7) return desired;
        direction = direction.normalize();
        Vec3d side = new Vec3d(-direction.z, 0.0, direction.x);
        double speed = Math.max(0.14, Math.sqrt(desired.x * desired.x + desired.z * desired.z));
        Vec3d[] candidates = {direction, side, side.multiply(-1.0),
            direction.add(side).normalize(), direction.subtract(side).normalize(), direction.multiply(-1.0)};
        var world = bot.getEntityWorld();
        for (Vec3d candidate : candidates) {
            if (candidate.lengthSquared() < 1.0E-7) continue;
            Vec3d step = candidate.normalize().multiply(speed);
            boolean clear = true;
            for (double scale : new double[]{0.65, 1.05}) {
                double x = bot.getX() + step.x * scale;
                double z = bot.getZ() + step.z * scale;
                int y = MathHelper.floor(bot.getY());
                for (int offset : new int[]{0, 1}) {
                    BlockPos pos = BlockPos.ofFloored(x, y + offset, z);
                    if (!world.getBlockState(pos).getCollisionShape(world, pos).isEmpty()) {
                        clear = false;
                        break;
                    }
                }
                if (!clear) break;
            }
            if (clear) return step;
        }
        return null;
    }

    private static Vec3d chooseSafeCombatVelocity(ServerPlayerEntity bot, Vec3d desired) {
        if (desired == null || desired.lengthSquared() < 1.0E-7) return Vec3d.ZERO;
        Vec3d direction = new Vec3d(desired.x, 0.0, desired.z).normalize();
        Vec3d side = new Vec3d(-direction.z, 0.0, direction.x);
        // Keep real incoming knockback momentum instead of flattening every
        // safe movement vector to the ordinary steering cap.
        double speed = Math.min(1.50, Math.sqrt(desired.x * desired.x + desired.z * desired.z));
        Vec3d[] candidates = new Vec3d[] { direction, side, side.multiply(-1.0),
            direction.add(side).normalize(), direction.subtract(side).normalize(),
            direction.multiply(-1.0) };
        for (Vec3d candidate : candidates) {
            if (candidate.lengthSquared() < 1.0E-7) continue;
            Vec3d step = candidate.normalize().multiply(Math.max(0.16, speed));
            if (hasSafeCombatStep(bot, step, 0.65) && hasSafeCombatStep(bot, step, 1.05)) {
                return step;
            }
        }
        return null;
    }

    private static boolean hasSafeCombatStep(ServerPlayerEntity bot, Vec3d movement, double scale) {
        var world = bot.getEntityWorld();
        double x = bot.getX() + movement.x * scale;
        double z = bot.getZ() + movement.z * scale;
        int baseY = MathHelper.floor(bot.getY());
        for (int offset : new int[] {0, -1, 1, -2}) {
            BlockPos feet = BlockPos.ofFloored(x, baseY + offset, z);
            BlockPos floor = feet.down();
            if (world.getBlockState(floor).getCollisionShape(world, floor).isEmpty()) continue;
            if (!world.getBlockState(feet).getCollisionShape(world, feet).isEmpty()
                || !world.getBlockState(feet.up()).getCollisionShape(world, feet.up()).isEmpty()) continue;
            if (!world.getFluidState(feet).isEmpty() || !world.getFluidState(feet.up()).isEmpty()) continue;
            return true;
        }
        return false;
    }

    private static void moveForwardLookingBack(ServerPlayerEntity bot, LivingEntity target) {
        // Keep the eyes on the opponent while the body actually retreats. Apply a
        // minimum backward impulse so healing phases do not stall at zero velocity.
        float targetYaw = yawToTarget(bot, target);
        bot.setYaw(targetYaw);
        bot.setHeadYaw(targetYaw);
        Vec3d backward = new Vec3d(Math.sin(Math.toRadians(targetYaw)), 0.0,
            -Math.cos(Math.toRadians(targetYaw))).normalize();
        Vec3d safe = chooseSafeCombatVelocity(bot, backward.multiply(0.24));
        if (safe == null) {
            Vec3d current = new Vec3d(bot.getVelocity().x, 0.0, bot.getVelocity().z);
            if (current.lengthSquared() > 0.0025) safe = current.normalize().multiply(0.12);
        }
        bot.forwardSpeed = -1.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(safe != null);
        if (safe != null) bot.setVelocity(safe.x, bot.getVelocity().y, safe.z);
    }

    private static void moveUnderwaterForwardDown(ServerPlayerEntity bot) {
        bot.setSwimming(true);
        bot.setPitch(90.0f);
        bot.setHeadYaw(bot.getYaw());
        Vec3d forward = new Vec3d(-Math.sin(Math.toRadians(bot.getYaw())), -0.12,
            Math.cos(Math.toRadians(bot.getYaw()))).normalize().multiply(0.18);
        bot.forwardSpeed = 1.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        Vec3d safe = chooseSafeWaterVelocity(bot, forward);
        if (safe == null) { bot.setVelocity(0.0, bot.getVelocity().y, 0.0); return; }
        bot.setVelocity(safe.x, forward.y, safe.z);
    }

    private static BlockPos findNearbyWaterFloor(ServerPlayerEntity bot) {
        BlockPos origin = bot.getBlockPos();
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        var world = bot.getEntityWorld();
        for (int dy = 1; dy <= 10; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos candidate = origin.add(dx, -dy, dz);
                    var block = world.getBlockState(candidate);
                    if (block.isAir() || block.isOf(Blocks.WATER) || !block.getFluidState().isEmpty()) continue;
                    if (!block.isSolidBlock(world, candidate)) continue;
                    double score = dy * 1.0 + Math.sqrt(dx * dx + dz * dz) * 1.5;
                    if (score < bestScore) { bestScore = score; best = candidate; }
                }
            }
        }
        return best;
    }

    private static boolean moveDiagonallyTowardWaterFloor(ServerPlayerEntity bot, BlockPos floor) {
        Vec3d destination = Vec3d.ofCenter(floor).add(0.0, 1.0, 0.0);
        Vec3d delta = destination.subtract(new Vec3d(bot.getX(), bot.getY(), bot.getZ()));
        if (delta.length() <= 0.80) return false;
        Vec3d movement = delta.normalize().multiply(0.18);
        bot.setSwimming(true);
        float yaw = (float)(Math.toDegrees(Math.atan2(movement.z, movement.x)) - 90.0);
        bot.setYaw(yaw);
        bot.setHeadYaw(yaw);
        bot.setPitch((float)-Math.toDegrees(Math.atan2(movement.y,
            Math.sqrt(movement.x * movement.x + movement.z * movement.z))));
        Vec3d safe = chooseSafeWaterVelocity(bot, movement);
        if (safe == null) { bot.setVelocity(0.0, bot.getVelocity().y, 0.0); return true; }
        bot.setVelocity(safe.x, movement.y, safe.z);
        return true;
    }

    private static boolean tickUnderwaterEscape(ServerPlayerEntity bot, State state) {
        if (state.waterEscapePhase == 0 && bot.isTouchingWater() && bot.getAir() <= 60) {
            state.waterEscapePhase = 1;
            state.waterEscapeTicks = 100;
        }
        if (state.waterEscapePhase == 0) return false;
        if (state.waterEscapePhase == 1) {
            if (!bot.isTouchingWater()) {
                state.waterEscapePhase = 2;
                state.waterEscapeTicks = 4;
                return true;
            }
            bot.setSwimming(true);
            bot.setPitch(-45.0f);
            bot.setHeadYaw(bot.getYaw());
            Vec3d forward = new Vec3d(-Math.sin(Math.toRadians(bot.getYaw())), 0.0,
                Math.cos(Math.toRadians(bot.getYaw()))).normalize().multiply(0.18);
            // Small swim impulse only; never reset airborne vertical velocity to +0.28.
            double vertical = Math.min(0.10, bot.getVelocity().y + 0.025);
            bot.setVelocity(forward.x, vertical, forward.z);
            if (bot.getAir() >= 290 || --state.waterEscapeTicks <= 0) {
                state.waterEscapePhase = 2;
                state.waterEscapeTicks = 4;
            }
            return true;
        }
        if (state.waterEscapePhase == 2) {
            if (state.waterEscapeTicks-- > 0 && bot.isTouchingWater()) {
                bot.setSwimming(true);
                bot.setPitch(45.0f);
                Vec3d forward = new Vec3d(-Math.sin(Math.toRadians(bot.getYaw())), 0.0,
                    Math.cos(Math.toRadians(bot.getYaw()))).normalize().multiply(0.15);
                bot.setVelocity(forward.x, Math.max(-0.10, bot.getVelocity().y - 0.025), forward.z);
                return true;
            }
            state.waterEscapePhase = 0;
            bot.setSwimming(false);
            bot.setPitch(0.0f);
        }
        return false;
    }

    private static void moveBackwardWhileEating(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d away;
        if (target != null && target.isAlive()) {
            away = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
        } else {
            Vec3d facing = bot.getRotationVec(1.0f);
            away = new Vec3d(-facing.x, 0.0, -facing.z);
        }
        if (away.lengthSquared() < 1.0E-4) {
            Vec3d facing = bot.getRotationVec(1.0f);
            away = new Vec3d(-facing.x, 0.0, -facing.z);
        }
        away = away.normalize().multiply(0.20);
        if (target != null && target.isAlive()) {
            float faceTargetYaw = yawToTarget(bot, target);
            bot.setYaw(faceTargetYaw);
            bot.setHeadYaw(faceTargetYaw);
        }
        Vec3d safe = chooseSafeCombatVelocity(bot, away);
        if (safe == null || safe.lengthSquared() < 1.0E-5) {
            Vec3d current = new Vec3d(bot.getVelocity().x, 0.0, bot.getVelocity().z);
            if (current.lengthSquared() > 0.0025) safe = current.normalize().multiply(0.12);
            else safe = away;
        }
        bot.forwardSpeed = -1.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        bot.setVelocity(safe.x, bot.getVelocity().y, safe.z);
        // Keep hopping during a retreating eat; jump() is only issued on landing,
        // so the bot repeats the hop naturally without cancelling item use.
        if (bot.isOnGround()) bot.jump();
    }

    private static int countNearbyOpponents(ServerPlayerEntity bot, double radius) {
        double radiusSquared = radius * radius;
        return (int) bot.getEntityWorld().getPlayers().stream()
            .filter(player -> player != bot && player.isAlive() && !bot.isTeammate(player)
                && bot.squaredDistanceTo(player) <= radiusSquared)
            .count();
    }

    private static boolean hasFoodInInventory(ServerPlayerEntity bot) {
        for (int slot = 0; slot < bot.getInventory().size(); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (!stack.isEmpty() && isFoodItem(Registries.ITEM.getId(stack.getItem()).getPath())) return true;
        }
        return false;
    }

    private static boolean hasGoldenAppleInInventory(ServerPlayerEntity bot) {
        for (int slot = 0; slot < bot.getInventory().size(); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (!stack.isEmpty() && (stack.isOf(Items.GOLDEN_APPLE)
                || stack.isOf(Items.ENCHANTED_GOLDEN_APPLE))) return true;
        }
        return false;
    }

    private static void equipBestArmor(ServerPlayerEntity bot) {
        var inventory = bot.getInventory();
        for (int slot = 0; slot < inventory.size(); slot++) {
            ItemStack candidate = inventory.getStack(slot);
            if (candidate.isEmpty()) continue;

            // In 1.21.11 the armor item API moved; identify the four humanoid
            // armor slots from the registered item path instead of depending
            // on the removed net.minecraft.item.ArmorItem class.
            String itemPath = Registries.ITEM.getId(candidate.getItem()).getPath();
            net.minecraft.entity.EquipmentSlot equipmentSlot;
            if (itemPath.endsWith("_helmet")) {
                equipmentSlot = net.minecraft.entity.EquipmentSlot.HEAD;
            } else if (itemPath.endsWith("_chestplate")) {
                equipmentSlot = net.minecraft.entity.EquipmentSlot.CHEST;
            } else if (itemPath.endsWith("_leggings")) {
                equipmentSlot = net.minecraft.entity.EquipmentSlot.LEGS;
            } else if (itemPath.endsWith("_boots")) {
                equipmentSlot = net.minecraft.entity.EquipmentSlot.FEET;
            } else {
                continue;
            }

            ItemStack worn = bot.getEquippedStack(equipmentSlot);
            if (armorScore(candidate) <= armorScore(worn)) continue;

            ItemStack replacement = candidate.copy();
            inventory.setStack(slot, worn.copy());
            bot.equipStack(equipmentSlot, replacement);
        }
    }

    private static void equipBestSword(ServerPlayerEntity bot) {
        var inventory = bot.getInventory();
        int bestSlot = -1;
        int bestScore = -1;
        // Search the full inventory so a stored sword replaces the axe after shield breaking.
        for (int slot = 0; slot < inventory.size(); slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty()) continue;
            String id = Registries.ITEM.getId(stack.getItem()).getPath();
            if (!id.endsWith("_sword")) continue;
            int material = id.startsWith("netherite_") ? 6
                : id.startsWith("diamond_") ? 5
                : id.startsWith("iron_") ? 4
                : id.startsWith("stone_") ? 3
                : id.startsWith("golden_") ? 2
                : id.startsWith("wooden_") ? 1 : 0;
            int score = material * 1000 + (stack.isDamageable() ? stack.getMaxDamage() - stack.getDamage() : 0);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        if (bestSlot >= 9) {
            inventory.swapSlotWithHotbar(bestSlot);
            bestSlot = inventory.getSelectedSlot();
        }
        if (bestSlot >= 0) inventory.setSelectedSlot(bestSlot);
    }

    private static boolean isHighTierThree(ServerPlayerEntity bot) {
        int diamondOrBetter = 0;
        for (net.minecraft.entity.EquipmentSlot slot : new net.minecraft.entity.EquipmentSlot[] {
            net.minecraft.entity.EquipmentSlot.HEAD, net.minecraft.entity.EquipmentSlot.CHEST,
            net.minecraft.entity.EquipmentSlot.LEGS, net.minecraft.entity.EquipmentSlot.FEET
        }) {
            String id = Registries.ITEM.getId(bot.getEquippedStack(slot).getItem()).getPath();
            if (id.startsWith("diamond_") || id.startsWith("netherite_")) diamondOrBetter++;
        }
        return diamondOrBetter >= 3;
    }

    private static int armorScore(ItemStack stack) {
        if (stack.isEmpty()) return 0;
        String id = Registries.ITEM.getId(stack.getItem()).getPath();
        int materialScore;
        if (id.startsWith("netherite_")) materialScore = 6;
        else if (id.startsWith("diamond_")) materialScore = 5;
        else if (id.startsWith("iron_")) materialScore = 4;
        else if (id.startsWith("chainmail_")) materialScore = 3;
        else if (id.startsWith("golden_")) materialScore = 2;
        else if (id.startsWith("leather_")) materialScore = 1;
        else materialScore = 0;
        return materialScore * 1000 + (stack.isDamageable() ? stack.getMaxDamage() - stack.getDamage() : 0);
    }

    private static boolean hasCobwebItem(ServerPlayerEntity bot) {
        for (int slot = 0; slot < bot.getInventory().size(); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (!stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).getPath().equals("cobweb")) return true;
        }
        return false;
    }

    private static boolean isSwordKitCached(ServerPlayerEntity bot,String id){long last=KIT_CHECK_TICKS.getOrDefault(id,Long.MIN_VALUE);if(!KIT_CACHE.containsKey(id)||serverTick-last>=100){KIT_CACHE.put(id,isSwordKit(bot));KIT_CHECK_TICKS.put(id,serverTick);}return KIT_CACHE.getOrDefault(id,false);}

    private static boolean isDiamondSmpKit(ServerPlayerEntity bot) {
        boolean shield = hasItem(bot, "shield") || !bot.getOffHandStack().isEmpty()
            && Registries.ITEM.getId(bot.getOffHandStack().getItem()).getPath().equals("shield");
        int diamondArmor = 0;
        for (net.minecraft.entity.EquipmentSlot slot : new net.minecraft.entity.EquipmentSlot[] {
            net.minecraft.entity.EquipmentSlot.HEAD, net.minecraft.entity.EquipmentSlot.CHEST,
            net.minecraft.entity.EquipmentSlot.LEGS, net.minecraft.entity.EquipmentSlot.FEET
        }) {
            String item = Registries.ITEM.getId(bot.getEquippedStack(slot).getItem()).getPath();
            if (item.startsWith("diamond_") && (item.endsWith("_helmet") || item.endsWith("_chestplate")
                || item.endsWith("_leggings") || item.endsWith("_boots"))) diamondArmor++;
        }
        int diamondTools = 0;
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty()) continue;
            String item = Registries.ITEM.getId(stack.getItem()).getPath();
            if (item.startsWith("diamond_") && (item.endsWith("_sword") || item.endsWith("_axe")
                || item.endsWith("_pickaxe") || item.endsWith("_shovel") || item.endsWith("_hoe"))) diamondTools++;
        }
        return shield && diamondArmor >= 3 && diamondTools >= 2;
    }

    private static boolean isNethSmpKit(ServerPlayerEntity bot) {
        boolean shield = hasItem(bot, "shield") || !bot.getOffHandStack().isEmpty()
            && Registries.ITEM.getId(bot.getOffHandStack().getItem()).getPath().equals("shield");
        int netheriteArmor = 0;
        for (net.minecraft.entity.EquipmentSlot slot : new net.minecraft.entity.EquipmentSlot[] {
            net.minecraft.entity.EquipmentSlot.HEAD, net.minecraft.entity.EquipmentSlot.CHEST,
            net.minecraft.entity.EquipmentSlot.LEGS, net.minecraft.entity.EquipmentSlot.FEET
        }) {
            String item = Registries.ITEM.getId(bot.getEquippedStack(slot).getItem()).getPath();
            if (item.startsWith("netherite_") && (item.endsWith("_helmet") || item.endsWith("_chestplate")
                || item.endsWith("_leggings") || item.endsWith("_boots"))) netheriteArmor++;
        }
        int netheriteTools = 0;
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty()) continue;
            String item = Registries.ITEM.getId(stack.getItem()).getPath();
            if (item.startsWith("netherite_") && (item.endsWith("_sword") || item.endsWith("_axe")
                || item.endsWith("_pickaxe") || item.endsWith("_shovel") || item.endsWith("_hoe"))) netheriteTools++;
        }
        // Pearls are deliberately not required: players may have used their stack already.
        return shield && netheriteArmor >= 3 && netheriteTools >= 2;
    }

    private static boolean isSwordKit(ServerPlayerEntity bot) {
        boolean swordFound = false;
        for (int slot = 0; slot < bot.getInventory().size(); slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty()) continue;
            String item = Registries.ITEM.getId(stack.getItem()).getPath();
            if (item.endsWith("_sword")) swordFound = true;
            if (item.equals("cobweb") || item.equals("wind_charge")
                || item.equals("mace") || item.contains("spear") || item.equals("trident")
                || item.equals("potion") || item.equals("splash_potion") || item.equals("lingering_potion")) {
                return false;
            }
        }
        return swordFound;
    }


    private static float missChance(ServerPlayerEntity bot, State state) {
        String difficulty = combatDifficulty(bot);
        if (difficulty.equals("hard")) return 0.05f;
        if (difficulty.equals("medium")) return 0.10f;
        return 0.20f;
    }

    private static void runPanicRetreat(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d away = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
        if (away.lengthSquared() < 0.0001) return;
        away = away.normalize().multiply(0.32);
        bot.setYaw((float)(Math.atan2(away.z, away.x) * 180.0 / Math.PI) - 90.0f);
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(0.0f);
        bot.setSprinting(true);
        bot.setVelocity(away.x, bot.getVelocity().y, away.z);
        if (bot.isOnGround()) bot.jump();
    }

    private static boolean hasExternalPriorityAction(ServerPlayerEntity bot) {
        var tags = bot.getCommandTags();
        return tags.contains("jnx_incoming_windcharge_emergency")
            || tags.contains("botrinex_action_priority")
            || tags.contains("jnx_hit_select")
            || tags.contains("jnx_uppercut_windup")
            || tags.contains("jnx_p_crit_gate")
            || tags.contains("jnx_falling_sprint")
            || tags.contains("jnx_combo_escape")
            || tags.contains("jnx_backstab")
            || tags.contains("jnx_reposition");
    }

    private static LivingEntity getCachedTarget(ServerPlayerEntity bot, String id) {
        // Two consecutive hits from the same opponent are an explicit revenge
        // override, including when this bot was given a command-assigned duel target.
        // Keep the attacker locked until that opponent is invalid or has disengaged.
        UUID revengeId = REVENGE_TARGETS.get(id);
        if (revengeId != null) {
            Entity revengeEntity = bot.getEntityWorld().getEntity(revengeId);
            if (revengeEntity instanceof LivingEntity revenge && revenge.isAlive()
                && revenge != bot && !isFriendly(bot, revenge) && isCombatTargetAllowed(revenge)) {
                if (!(revenge instanceof PlayerEntity) || bot.squaredDistanceTo(revenge) <= 144.0) {
                    TARGET_CACHE.put(id, revengeId);
                    TARGETS.remove(id);
                    BASE_TARGETS.remove(id);
                    return revenge;
                }
            }
            REVENGE_TARGETS.remove(id);
        }
        // A command-assigned duel target remains authoritative unless the two-hit
        // revenge rule above has explicitly taken ownership.
        UUID assignedId = TARGETS.get(id);
        if (assignedId != null) {
            Entity assignedEntity = bot.getEntityWorld().getEntity(assignedId);
            if (assignedEntity instanceof LivingEntity assigned && assigned.isAlive()
                && assigned != bot && !isFriendly(bot, assigned) && isCombatTargetAllowed(assigned)) {
                TARGET_CACHE.put(id, assignedId);
                return assigned;
            }
            TARGETS.remove(id);
            BASE_TARGETS.remove(id);
        }
        LivingEntity teamFightTarget = resolveTeamFightTarget(bot);
        if (teamFightTarget != null) {
            TARGET_CACHE.put(id, teamFightTarget.getUuid());
            return teamFightTarget;
        }
        UUID cachedId = TARGET_CACHE.get(id);
        Entity cachedEntity = cachedId == null ? null : bot.getEntityWorld().getEntity(cachedId);
        boolean cachedTargetValid = cachedEntity instanceof LivingEntity living
            && isCombatTargetAllowed(living) && living != bot && !isFriendly(bot, living);
        if (!cachedTargetValid) {
            long lastRescueScan = TEAMMATE_RESCUE_SCAN_TICKS.getOrDefault(id, serverTick - 3L);
            if (serverTick - lastRescueScan >= 3L) {
                TEAMMATE_RESCUE_SCAN_TICKS.put(id, serverTick);
                LivingEntity rescueTarget = findLowHealthTeammateThreat(bot);
                if (rescueTarget != null) TEAMMATE_RESCUE_CACHE.put(id, rescueTarget.getUuid());
                else TEAMMATE_RESCUE_CACHE.remove(id);
            }
            UUID rescueId = TEAMMATE_RESCUE_CACHE.get(id);
            Entity rescueEntity = rescueId == null ? null : bot.getEntityWorld().getEntity(rescueId);
            if (rescueEntity instanceof LivingEntity rescue && rescue.isAlive() && !isFriendly(bot, rescue)) {
                TARGET_CACHE.put(id, rescue.getUuid());
                return rescue;
            }
        }
        boolean cachedAttacker = cachedId != null && RECENT_ATTACKERS.getOrDefault(id, Map.of()).containsKey(cachedId);
        // Being caught in a cobweb is not a reason to abandon an opponent.
        // Keep the current target locked; only distance can release a revenge target.
        boolean releasePressureTarget = cachedAttacker && cachedEntity instanceof PlayerEntity attacker
            && bot.squaredDistanceTo(attacker) >= 9.0;
        long lastScan = TARGET_SCAN_TICKS.getOrDefault(id, serverTick - 20);
        boolean scanDue = serverTick - lastScan >= 20;
        if ((cachedId == null && scanDue) || (cachedId != null && (!cachedTargetValid || scanDue || releasePressureTarget))) {
            LivingEntity refreshed = resolveTarget(bot, id);
            TARGET_SCAN_TICKS.put(id, serverTick);
            if (refreshed == null) TARGET_CACHE.remove(id);
            else TARGET_CACHE.put(id, refreshed.getUuid());
            return refreshed;
        }
        return (LivingEntity) cachedEntity;
    }

    /**
     * Distributes bots on a scoreboard team across distinct members of the
     * nearest opposing scoreboard team. Extra allies only stack when they
     * outnumber the available opponents.
     */
    private static LivingEntity resolveTeamFightTarget(ServerPlayerEntity bot) {
        if (TARGETS.containsKey(key(bot.getName().getString()))) return null;
        var team = bot.getScoreboardTeam();
        if (team == null) return null;
        double maxDistance = BotConfig.forBot(bot.getName().getString()).maxTargetDistance;
        double maxDistanceSquared = maxDistance * maxDistance;
        // Include the real player as a team member. Excluding non-bot players
        // made the player's side appear one member smaller and broke NvN target
        // distribution for small teams such as 2v2.
        java.util.List<ServerPlayerEntity> allies = bot.getEntityWorld().getPlayers().stream()
            .filter(player -> player.isAlive() && player.getScoreboardTeam() == team)
            .sorted(java.util.Comparator.comparing(player -> player.getUuid().toString()))
            .toList();
        if (allies.size() < 2) return null;
        int allyIndex = allies.indexOf(bot);
        if (allyIndex < 0) return null;

        java.util.List<ServerPlayerEntity> enemyCandidates = bot.getEntityWorld().getPlayers().stream()
            .filter(player -> player != bot && isCombatTargetAllowed(player) && player.getScoreboardTeam() != null
                && player.getScoreboardTeam() != team && bot.squaredDistanceTo(player) <= maxDistanceSquared
                && isPerceptibleForNewTarget(bot, player))
            .toList();
        if (enemyCandidates.size() < 2) return null;
        ServerPlayerEntity nearestEnemy = enemyCandidates.stream()
            .min(java.util.Comparator.comparingDouble(bot::squaredDistanceTo)).orElse(null);
        if (nearestEnemy == null) return null;
        var enemyTeam = nearestEnemy.getScoreboardTeam();
        java.util.List<ServerPlayerEntity> enemies = enemyCandidates.stream()
            .filter(player -> player.getScoreboardTeam() == enemyTeam)
            .sorted(java.util.Comparator.comparing(player -> player.getUuid().toString()))
            .toList();
        if (enemies.size() < 2) return null;
        return enemies.get(allyIndex % enemies.size());
    }

    /**
     * Only assists a nearby critically-low-health bot teammate when this bot
     * currently has no valid target of its own. It never pulls an active fighter
     * away from an existing duel.
     */
    private static LivingEntity findLowHealthTeammateThreat(ServerPlayerEntity bot) {
        PlayerEntity bestThreat = null;
        double bestScore = Double.MAX_VALUE;
        for (ServerPlayerEntity ally : BotManager.all()) {
            if (ally == null || ally == bot || !ally.isAlive() || !bot.isTeammate(ally)
                || ally.getHealth() > 6.0f || bot.squaredDistanceTo(ally) > 25.0) continue;
            Map<UUID, Long> recentHits = RECENT_ATTACKERS.getOrDefault(key(ally.getName().getString()), Map.of());
            for (PlayerEntity enemy : bot.getEntityWorld().getPlayers()) {
                if (enemy == bot || enemy == ally || !isCombatTargetAllowed(enemy) || isFriendly(bot, enemy)
                    || ally.squaredDistanceTo(enemy) > 25.0) continue;
                long lastHit = recentHits.getOrDefault(enemy.getUuid(), -1000L);
                boolean recentlyAttackedAlly = serverTick - lastHit <= 60;
                double score = ally.squaredDistanceTo(enemy) - (recentlyAttackedAlly ? 100.0 : 0.0);
                if (score < bestScore) {
                    bestScore = score;
                    bestThreat = enemy;
                }
            }
        }
        return bestThreat;
    }

    /**
     * Fresh target acquisition respects stealth. A crouching/invisible player is
     * detectable through direct line of sight or nearby audible activity. Targets
     * already explicitly assigned/cached are handled before this filter.
     */
    private static boolean isPerceptibleForNewTarget(ServerPlayerEntity bot, PlayerEntity player) {
        if (player == null || bot == null) return false;
        boolean stealth = player.isSneaking() || player.hasStatusEffect(StatusEffects.INVISIBILITY);
        if (!stealth || bot.canSee(player)) return true;
        double distanceSq = bot.squaredDistanceTo(player);
        double hearingRadius = player.isSneaking() ? 6.0 : 10.0;
        if (distanceSq > hearingRadius * hearingRadius) return false;
        Vec3d velocity = player.getVelocity();
        // Crouch footsteps are quieter, not silent: they can still be heard nearby.
        boolean movingAudibly = velocity.horizontalLengthSquared() > 0.0064;
        boolean actionAudible = player.isSprinting() || player.handSwinging
            || player.isUsingItem() || Math.abs(velocity.y) > 0.12;
        return movingAudibly || actionAudible;
    }

    private static LivingEntity resolveTarget(ServerPlayerEntity bot, String id) {
        // Explicitly assigned targets always win over opportunistic revenge targets.
        UUID explicitId = TARGETS.get(id);
        if (explicitId != null) {
            Entity found = bot.getEntityWorld().getEntity(explicitId);
            if (found instanceof LivingEntity living && living.isAlive() && living != bot
                && !isFriendly(bot, living) && isCombatTargetAllowed(living)) return living;
            TARGETS.remove(id);
            BASE_TARGETS.remove(id);
        }
        if (BotConfig.get().revengeEnabled) {
            Map<UUID, Long> attackers = RECENT_ATTACKERS.computeIfAbsent(id, ignored -> new HashMap<>());
            attackers.entrySet().removeIf(entry -> serverTick - entry.getValue() > 100
                || !(bot.getEntityWorld().getEntity(entry.getKey()) instanceof LivingEntity living) || !living.isAlive());
            java.util.List<LivingEntity> nearbyAttackers = new java.util.ArrayList<>();
            for (UUID attackerId : attackers.keySet()) {
                Entity entity = bot.getEntityWorld().getEntity(attackerId);
                boolean attackerIsBot = entity instanceof PlayerEntity p && BotManager.get(p.getName().getString()) != null;
                if (entity instanceof PlayerEntity living && isCombatTargetAllowed(living) && living != bot && !isFriendly(bot, living)
                    && (!attackerIsBot || BotConfig.forBot(bot.getName().getString()).targetBots)
                    && isPerceptibleForNewTarget(bot, living)
                    && bot.squaredDistanceTo(living) < 9.0 && !isCobwebbed(living)) nearbyAttackers.add(living);
            }
            if (!nearbyAttackers.isEmpty()) {
                LivingEntity weakest = nearbyAttackers.stream()
                    .min(java.util.Comparator.comparingDouble(BotAiController::weaknessScore)).orElse(null);
                return weakest;
            }
            UUID revengeId = REVENGE_TARGETS.get(id);
            if (revengeId != null) {
                Entity found = bot.getEntityWorld().getEntity(revengeId);
                if (found instanceof PlayerEntity living && isCombatTargetAllowed(living) && living != bot && !isFriendly(bot, living)
                    && bot.squaredDistanceTo(living) < 9.0 && !isCobwebbed(living)) return living;
            }
        }
        UUID baseId = BASE_TARGETS.get(id);
        if (baseId != null) {
            Entity baseEntity = bot.getEntityWorld().getEntity(baseId);
            if (baseEntity instanceof PlayerEntity basePlayer && isCombatTargetAllowed(basePlayer) && basePlayer != bot && !isFriendly(bot, basePlayer)
                && bot.squaredDistanceTo(basePlayer) <= BotConfig.forBot(bot.getName().getString()).maxTargetDistance
                    * BotConfig.forBot(bot.getName().getString()).maxTargetDistance) return basePlayer;
            BASE_TARGETS.remove(id);
        }
        BotConfig profile=BotConfig.forBot(bot.getName().getString());if(!profile.swordAutoTargetEnabled)return null;
        PlayerEntity weakest = null;
        double best = Double.MAX_VALUE;
        double maxSq = profile.maxTargetDistance * profile.maxTargetDistance;
        for (PlayerEntity player : bot.getEntityWorld().getPlayers()) {
            boolean isBot = BotManager.get(player.getName().getString()) != null;
            if (player == bot || !isCombatTargetAllowed(player) || isFriendly(bot, player) || (isBot && !profile.targetBots)) continue;
            double distanceSq = bot.squaredDistanceTo(player);
            if (distanceSq > maxSq) continue;
            double score = weaknessScore(player) + Math.sqrt(distanceSq) * 0.35;
            if (!isPerceptibleForNewTarget(bot, player)) continue;
            if (score < best) { best = score; weakest = player; }
        }
        if (weakest != null) BASE_TARGETS.put(id, weakest.getUuid());
        return weakest;
    }

    private static LivingEntity resolveTemporaryDefenseTarget(ServerPlayerEntity bot, String id, LivingEntity assigned) {
        UUID baseId = BASE_TARGETS.get(id);
        Entity baseEntity = baseId == null ? null : bot.getEntityWorld().getEntity(baseId);
        if (resolveTeamFightTarget(bot) == null && baseEntity instanceof LivingEntity baseTarget
            && isCombatTargetAllowed(baseTarget) && baseTarget != bot && !isFriendly(bot, baseTarget)) assigned = baseTarget;
        if (assigned == null || !assigned.isAlive()) {
            TEMP_DEFENSE_TARGETS.remove(id);
            return assigned;
        }
        // A vulnerable assigned opponent (five hearts or less) always keeps priority.
        if (assigned.getHealth() <= 10.0f || bot.squaredDistanceTo(assigned) < 16.0) {
            TEMP_DEFENSE_TARGETS.remove(id);
            return assigned;
        }
        UUID activeId = TEMP_DEFENSE_TARGETS.get(id);
        if (activeId != null) {
            Entity activeEntity = bot.getEntityWorld().getEntity(activeId);
            if (activeEntity instanceof PlayerEntity active && isCombatTargetAllowed(active)
                && !isFriendly(bot, active)) {
                double distance = Math.sqrt(bot.squaredDistanceTo(active));
                if (distance > 3.5) return active;
                TEMP_DEFENSE_TARGETS.remove(id);
                Map<UUID, Long> recent = RECENT_ATTACKERS.get(id);
                if (recent != null) recent.remove(activeId);
                DEFENSE_IGNORE_UNTIL.put(id, serverTick + 20);
                return assigned;
            }
            TEMP_DEFENSE_TARGETS.remove(id);
        }
        Map<UUID, Long> attackers = RECENT_ATTACKERS.getOrDefault(id, Map.of());
        if (serverTick < DEFENSE_IGNORE_UNTIL.getOrDefault(id, 0L)) return assigned;
        Map<UUID, Integer> hitStreaks = INCOMING_HIT_STREAKS.getOrDefault(id, Map.of());
        PlayerEntity attacker = attackers.entrySet().stream()
            .filter(entry -> serverTick - entry.getValue() <= 10)
            .filter(entry -> hitStreaks.getOrDefault(entry.getKey(), 0) >= 2)
            .map(entry -> bot.getEntityWorld().getEntity(entry.getKey()))
            .filter(entity -> entity instanceof PlayerEntity)
            .map(entity -> (PlayerEntity) entity)
            .filter(player -> player != bot && isCombatTargetAllowed(player) && !isFriendly(bot, player)
                && (BotManager.get(player.getName().getString()) == null
                    || BotConfig.forBot(bot.getName().getString()).targetBots)
                && bot.squaredDistanceTo(player) <= 36.0)
            .min(java.util.Comparator.comparingDouble(bot::squaredDistanceTo)).orElse(null);
        if (attacker != null && bot.squaredDistanceTo(attacker) > 12.25) {
            TEMP_DEFENSE_TARGETS.put(id, attacker.getUuid());
            return attacker;
        }
        return assigned;
    }

    private static void recordNearbyAttackers(ServerPlayerEntity bot, String id) {
        long lastScan = ATTACKER_SCAN_TICKS.getOrDefault(id, serverTick - 3L);
        if (serverTick - lastScan < 3L) return;
        ATTACKER_SCAN_TICKS.put(id, serverTick);
        Map<UUID, Long> attackers = RECENT_ATTACKERS.computeIfAbsent(id, ignored -> new HashMap<>());
        for (PlayerEntity player : bot.getEntityWorld().getPlayers()) {
            if (player == bot || !isCombatTargetAllowed(player) || isFriendly(bot, player)
                || !isPerceptibleForNewTarget(bot, player) || !player.handSwinging) continue;
            if (bot.squaredDistanceTo(player) > 16.0) continue;
            Vec3d towardBot = bot.getEyePos().subtract(player.getEyePos()).normalize();
            if (player.getRotationVec(1.0f).normalize().dotProduct(towardBot) < 0.45) continue;
            attackers.put(player.getUuid(), serverTick);
        }
    }

    private static boolean isFriendly(LivingEntity first, LivingEntity second) {
        return first != null && second != null && first != second && first.isTeammate(second);
    }

    private static boolean isCobwebbed(LivingEntity entity) {
        if (entity == null || !entity.isAlive()) return false;
        var world = entity.getEntityWorld();
        BlockPos feet = entity.getBlockPos();
        return world.getBlockState(feet).isOf(Blocks.COBWEB)
            || world.getBlockState(feet.up()).isOf(Blocks.COBWEB)
            || world.getBlockState(BlockPos.ofFloored(entity.getEyePos())).isOf(Blocks.COBWEB);
    }

    private static boolean hasMediumDurabilityAdvantage(ServerPlayerEntity bot, LivingEntity target, String id) {
        if (!"medium".equals(combatDifficulty(bot))
            || target == null || !target.isAlive()) {
            DURABILITY_COMPARISONS.remove(id);
            return false;
        }

        DurabilityComparison cached = DURABILITY_COMPARISONS.get(id);
        if (cached == null || !target.getUuid().equals(cached.targetId())
            || serverTick - cached.checkedTick() >= DURABILITY_REFRESH_TICKS) {
            int botRemaining = remainingArmorDurability(bot);
            int targetRemaining = remainingArmorDurability(target);
            cached = new DurabilityComparison(target.getUuid(), serverTick, botRemaining, targetRemaining);
            DURABILITY_COMPARISONS.put(id, cached);
        }
        return cached.botHasAdvantage();
    }

    private static int remainingArmorDurability(LivingEntity entity) {
        int remaining = 0;
        for (net.minecraft.entity.EquipmentSlot slot : new net.minecraft.entity.EquipmentSlot[] {
            net.minecraft.entity.EquipmentSlot.HEAD, net.minecraft.entity.EquipmentSlot.CHEST,
            net.minecraft.entity.EquipmentSlot.LEGS, net.minecraft.entity.EquipmentSlot.FEET
        }) {
            ItemStack armor = entity.getEquippedStack(slot);
            if (armor.isEmpty() || !armor.isDamageable()) continue;
            remaining += Math.max(0, armor.getMaxDamage() - armor.getDamage());
        }
        return remaining;
    }

    private static double weaknessScore(LivingEntity entity) {
        double score = entity.getHealth() * 10.0;
        for (net.minecraft.entity.EquipmentSlot slot : new net.minecraft.entity.EquipmentSlot[] {
            net.minecraft.entity.EquipmentSlot.HEAD, net.minecraft.entity.EquipmentSlot.CHEST,
            net.minecraft.entity.EquipmentSlot.LEGS, net.minecraft.entity.EquipmentSlot.FEET }) {
            ItemStack armor = entity.getEquippedStack(slot);
            if (armor.isEmpty()) continue;
            String item = Registries.ITEM.getId(armor.getItem()).getPath();
            int tier = item.startsWith("netherite_") ? 6 : item.startsWith("diamond_") ? 5
                : item.startsWith("iron_") ? 4 : item.startsWith("chainmail_") ? 3
                : item.startsWith("golden_") ? 2 : item.startsWith("leather_") ? 1 : 0;
            double durability = armor.isDamageable() ? 1.0 - (double)armor.getDamage() / Math.max(1, armor.getMaxDamage()) : 0.0;
            score += tier * 2.0 + durability * 4.0;
        }
        return score;
    }

    private static boolean isHeadWebbed(LivingEntity target) {
        if (target == null || !target.isAlive()) return false;
        BlockPos feet = target.getBlockPos();
        return target.getEntityWorld().getBlockState(feet.up()).isOf(Blocks.COBWEB)
            || target.getEntityWorld().getBlockState(BlockPos.ofFloored(target.getEyePos())).isOf(Blocks.COBWEB);
    }

    private static boolean isPressurePlateWebbed(LivingEntity target) {
        if (target == null || !target.isAlive()) return false;
        var world = target.getEntityWorld();
        BlockPos feet = target.getBlockPos();
        boolean headWeb = isHeadWebbed(target);
        boolean feetWeb = world.getBlockState(feet).isOf(Blocks.COBWEB);
        boolean plateAtFeet = isPressurePlate(world.getBlockState(feet))
            || isPressurePlate(world.getBlockState(feet.down()));
        return headWeb || feetWeb || plateAtFeet;
    }

    private static boolean isPressurePlate(net.minecraft.block.BlockState state) {
        return Registries.BLOCK.getId(state.getBlock()).getPath().endsWith("pressure_plate");
    }

    private static boolean isStandingOnPressurePlate(LivingEntity target) {
        if (target == null || !target.isAlive()) return false;
        var world = target.getEntityWorld();
        BlockPos feet = target.getBlockPos();
        return isPressurePlate(world.getBlockState(feet))
            || isPressurePlate(world.getBlockState(feet.down()));
    }

    private static void applyPressureTrapStance(ServerPlayerEntity bot, LivingEntity target, State state) {
        Vec3d toward = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        double horizontalDistance = toward.length();
        // Keep closing distance for feet-webbed targets too. The old code only
        // approached head-webbed targets, then froze in place against feet webs.
        if (horizontalDistance > 2.65) {
            if (state.pressureTrapSneaking) {
                bot.setSneaking(false);
                state.pressureTrapSneaking = false;
            }
            state.pressureTrapStrafeTicks = 0;
            if (toward.lengthSquared() > 0.0001) toward = toward.normalize().multiply(0.26);
            double yVelocity = bot.getVelocity().y;
            if (target.getY() > bot.getY() + 0.8 && bot.isOnGround()) yVelocity = 0.32;
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setVelocity(toward.x, yVelocity, toward.z);
            bot.setSprinting(bot.isOnGround());
            return;
        }
        if (!state.pressureTrapSneaking) {
            bot.setSneaking(true);
            state.pressureTrapSneaking = true;
        }
        Vec3d from = bot.getEyePos();
        Vec3d to = Vec3d.ofCenter(target.getBlockPos());
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        bot.setYaw(MathHelper.wrapDegrees(yaw));
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
        if (!bot.canSee(target)) {
            if (state.pressureTrapStrafeTicks <= 0) {
                state.pressureTrapStrafeTicks = 8 + RANDOM.nextInt(8);
                if (RANDOM.nextFloat() < 0.35f) state.pressureTrapStrafeSign *= -1;
            }
            state.pressureTrapStrafeTicks--;
            Vec3d approachDirection = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
            if (approachDirection.lengthSquared() > 0.0001) {
                approachDirection = approachDirection.normalize();
                // Move toward the target when terrain blocks the view instead of crouching in place.
                Vec3d approach = approachDirection.multiply(0.20);
                double yVelocity = bot.getVelocity().y;
                if (target.getY() > bot.getY() + 0.8 && bot.isOnGround()) yVelocity = 0.32;
                bot.setVelocity(approach.x, yVelocity, approach.z);
            }
            bot.setSprinting(false);
        } else {
            state.pressureTrapStrafeTicks = 0;
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
            bot.setSprinting(false);
        }
    }

    private static void aimAt(ServerPlayerEntity bot, LivingEntity target, State state, double distance) {
        if (state.aimDisabledTicks > 0) return;
        Vec3d from = bot.getEyePos();
        if (state.aimOffsetTicks-- <= 0) {
            state.aimOffsetTicks = 8 + RANDOM.nextInt(9);
            state.aimOffsetX = (RANDOM.nextDouble() - 0.5) * 0.22;
            state.aimOffsetY = (RANDOM.nextDouble() - 0.5) * 0.12;
            state.aimOffsetZ = (RANDOM.nextDouble() - 0.5) * 0.22;
        }
        Vec3d to = target.getEyePos().add(state.aimOffsetX, -0.22 + state.aimOffsetY, state.aimOffsetZ);
        // Start the turn-back during the final few retreat ticks, before movement releases.
        if ((state.movementMode == 5 || state.movementMode == 6 || state.movementMode == 1)
            && state.movementTicks > 0 && state.movementTicks <= 3) {
            state.aimOffsetX *= 0.35;
            state.aimOffsetZ *= 0.35;
        }
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        if (state.closeAimMissTicks > 0) {
            yaw += state.closeMissYaw;
            pitch += state.closeMissPitch;
        }
        float turnRate = isSmart(bot) ? (distance < 3.0 ? 30.0f : 24.0f) : switch (combatDifficulty(bot)) {
            case "hard" -> distance < 3.0 ? 25.0f : 19.0f;
            case "medium" -> distance < 3.0 ? 21.0f : 16.0f;
            case "normal" -> distance < 3.0 ? 17.0f : 13.0f;
            default -> distance < 3.0 ? 14.0f : 11.0f;
        };
        turnRate *= BotConfig.forBot(bot.getName().getString()).aimTurnMultiplier / 100.0f;
        if (MaceThreatController.isActive(bot)) turnRate *= 0.33333334f;
        float nextYaw = approachAngle(bot.getYaw(), yaw, turnRate);
        bot.setYaw(nextYaw);
        // Smart mode keeps body and head on one stable facing target. Separate
        // turn rates caused visible head/body desynchronization during fast jukes.
        bot.setHeadYaw(isSmart(bot) ? nextYaw : approachAngle(bot.getHeadYaw(), yaw, turnRate + 2.0f));
        bot.setPitch(approachAngle(bot.getPitch(), pitch, isSmart(bot) ? 18.0f : 11.0f));
    }

    /** Reject a short movement segment if it would enter a cobweb at feet or head height. */
    private static boolean isCobwebInMovementPath(ServerPlayerEntity bot, Vec3d movement) {
        if (bot == null || movement == null || movement.horizontalLengthSquared() < 0.0004) return false;
        Vec3d start = new Vec3d(bot.getX(), bot.getY(), bot.getZ());
        Vec3d direction = new Vec3d(movement.x, 0.0, movement.z).normalize();
        // Sample the next ~1.2 blocks in small increments so diagonal strafes
        // cannot clip a web that a destination-only check would miss.
        for (double step = 0.35; step <= 1.25; step += 0.30) {
            BlockPos feet = BlockPos.ofFloored(start.x + direction.x * step, start.y, start.z + direction.z * step);
            if (bot.getEntityWorld().getBlockState(feet).isOf(Blocks.COBWEB)
                || bot.getEntityWorld().getBlockState(feet.up()).isOf(Blocks.COBWEB)) return true;
        }
        return false;
    }

    /** Prevent melee damage from being applied through any collidable block. */
    private static boolean hasClearAttackLine(ServerPlayerEntity bot, LivingEntity target) {
        if (bot == null || target == null || !target.isAlive()) return false;
        Vec3d from = bot.getEyePos();
        Vec3d to = target.getEyePos();
        HitResult hit = bot.getEntityWorld().raycast(new net.minecraft.world.RaycastContext(
            from, to, net.minecraft.world.RaycastContext.ShapeType.COLLIDER,
            net.minecraft.world.RaycastContext.FluidHandling.NONE, bot));
        if (hit.getType() == HitResult.Type.MISS) return true;
        if (hit instanceof BlockHitResult blockHit
            && bot.getEntityWorld().getBlockState(blockHit.getBlockPos()).isOf(Blocks.COBWEB)) {
            BlockPos feet = target.getBlockPos();
            BlockPos eye = BlockPos.ofFloored(target.getEyePos());
            return blockHit.getBlockPos().equals(feet)
                || blockHit.getBlockPos().equals(feet.up())
                || blockHit.getBlockPos().equals(eye);
        }
        return false;
    }

    private static boolean isCobwebBlockingAttack(ServerPlayerEntity bot, LivingEntity target, double distance) {
        if (distance <= 0.0) return false;
        HitResult hit = bot.raycast(distance + 0.15, 1.0f, false);
        if (hit.getType() != HitResult.Type.BLOCK || !(hit instanceof BlockHitResult blockHit)) return false;
        BlockState blocking = bot.getEntityWorld().getBlockState(blockHit.getBlockPos());
        String blockId = Registries.BLOCK.getId(blocking.getBlock()).getPath();
        // A cobweb intersecting the opponent's own body is not cover. Let axe
        // shield-break hits and melee punish attacks reach the trapped opponent.
        if (blocking.isOf(Blocks.COBWEB)) {
            BlockPos feet = target.getBlockPos();
            if (blockHit.getBlockPos().equals(feet) || blockHit.getBlockPos().equals(feet.up())
                || blockHit.getBlockPos().equals(BlockPos.ofFloored(target.getEyePos()))) return false;
        }
        return blocking.isOf(Blocks.COBWEB) || blockId.endsWith("lever")
            || blockId.endsWith("_button");
    }

    private static boolean isFacingTarget(ServerPlayerEntity bot, LivingEntity target, float tolerance) {
        Vec3d look = bot.getRotationVec(1.0f).normalize();
        Vec3d toTarget = target.getEyePos().subtract(bot.getEyePos()).normalize();
        double dot = MathHelper.clamp(look.dotProduct(toTarget), -1.0, 1.0);
        return Math.toDegrees(Math.acos(dot)) <= tolerance;
    }

    private static float approachAngle(float current, float target, float maxStep) {
        float difference = MathHelper.wrapDegrees(target - current);
        return current + MathHelper.clamp(difference, -maxStep, maxStep);
    }

    private static void stop(ServerPlayerEntity bot) {
        if (bot == null) return;
        TrappedTargetBowController.reset(bot);
        NnStyleController.reset(bot);
        State state = STATES.get(key(bot.getName().getString()));
        if (state != null) {
            if (state.windHealPhase > 0) finishWindchargeHeal(bot, state);
            if (state.autoEating) {
                if (bot.isUsingItem() && !bot.getActiveItem().isEmpty()
                    && isFoodItem(Registries.ITEM.getId(bot.getActiveItem().getItem()).getPath())) {
                    bot.clearActiveItem();
                }
                restoreAutoEatSelection(bot, state);
                state.autoEating = false;
                state.autoEatWasUsing = false;
                state.autoEatUsesRemaining = 0;
            }
        }
        CobwebController.cancelDefensiveMining(bot);
        AdvancedChaseController.reset(bot);
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
    }

    private static boolean isSmart(ServerPlayerEntity bot) {
        return "smart".equals(BotManager.difficulty(bot.getName().getString()));
    }

    private static String combatDifficulty(ServerPlayerEntity bot) {
        String difficulty = BotManager.difficulty(bot.getName().getString());
        return ("nn".equals(difficulty) || "smart".equals(difficulty)) ? "hard" : difficulty;
    }

    private static String key(String name) {
        return name.toLowerCase(java.util.Locale.ROOT);
    }
}
