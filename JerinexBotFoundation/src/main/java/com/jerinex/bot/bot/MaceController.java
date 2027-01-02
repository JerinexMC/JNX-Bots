package com.jerinex.bot.bot;

import com.jerinex.bot.config.BotConfig;
import net.minecraft.entity.Entity;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Tick-driven wind-charge mace combo controller. */
public final class MaceController {
    private static final Map<UUID, Combo> COMBOS = new HashMap<>();
    private static final Map<UUID, TargetChoice> TARGET_CHOICES = new HashMap<>();
    private static final Map<UUID, Long> NEXT_RANDOM_OPPORTUNITY = new HashMap<>();
    private static final Map<UUID, Long> MACE_COOLDOWN_UNTIL_MS = new HashMap<>();
    private static final Map<UUID, DragonMaceState> DRAGON_MACE = new HashMap<>();
    private static final Map<UUID, Long> NEXT_LOW_HEALTH_SCAN = new HashMap<>();
    private static final Map<UUID, LowHealthAssignment> LOW_HEALTH_ASSIGNMENTS = new HashMap<>();

    private static final class DragonMaceState {
        int phase;
        long actionTick;
        UUID dragon;
        boolean axeEquipped;
    }

    private record TargetChoice(UUID targetId, long checkedTick) {}
    private record LowHealthAssignment(UUID botId, long expiresAt) {}

    private static final class Combo {
        int phase;
        long startedAt;
        long actionAt;
        boolean started;
        boolean aimedDown;
        boolean windChargeUsed;
        boolean maceSwitchStarted;
        UUID target;
        float previousYaw;
        float previousPitch;
    }

    private MaceController() {}

    public static void recordAttack(LivingEntity attacker) {
        if (attacker == null || !attacker.getMainHandStack().isOf(Items.MACE)) return;
        long cooldownMs = BotConfig.getMaceCooldownSeconds() * 1000L;
        if (cooldownMs <= 0L) {
            MACE_COOLDOWN_UNTIL_MS.remove(attacker.getUuid());
            return;
        }
        MACE_COOLDOWN_UNTIL_MS.put(attacker.getUuid(), System.currentTimeMillis() + cooldownMs);
        // Mirror the configured server-side cooldown into Minecraft's native item
        // cooldown manager so the normal white hotbar sweep is visible to clients.
        if (attacker instanceof PlayerEntity player) {
            player.getItemCooldownManager().set(Items.MACE.getDefaultStack(), Math.max(1, (int)Math.ceil(cooldownMs / 50.0)));
        }
    }

    /**
     * Announces the end of long mace cooldowns for real players and clears the
     * custom cooldown entry exactly once. Called from the server tick loop.
     */
    public static void tickCooldownFeedback(MinecraftServer server) {
        if (server == null) return;
        long now = System.currentTimeMillis();
        boolean announce = BotConfig.getMaceCooldownSeconds() >= 20;
        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            Long until = MACE_COOLDOWN_UNTIL_MS.get(player.getUuid());
            if (until == null || now < until) continue;
            MACE_COOLDOWN_UNTIL_MS.remove(player.getUuid());
            if (!announce || BotManager.get(player.getName().getString()) != null) continue;
            player.sendMessage(Text.literal("⚒ ᴍᴀᴄᴇ ʀᴇᴀᴅʏ").formatted(Formatting.GRAY), false);
            player.getEntityWorld().playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.PLAYERS, 0.65f, 1.35f);
        }
    }

    public static boolean isComboActive(ServerPlayerEntity bot) {
        return bot != null && COMBOS.containsKey(bot.getUuid());
    }

    /** Abort an offensive combo when universal survival eating takes priority. */
    public static void cancel(ServerPlayerEntity bot, MinecraftServer server) {
        if (bot == null) return;
        if (COMBOS.containsKey(bot.getUuid())) finish(bot, server);
    }

    public static boolean isOnCooldown(UUID attacker) {
        if (attacker == null) return false;
        long until = MACE_COOLDOWN_UNTIL_MS.getOrDefault(attacker, 0L);
        // Keep expired entries until the server-tick feedback handler consumes
        // them, otherwise an attack on the first ready tick could suppress the alert.
        if (until <= System.currentTimeMillis()) return false;
        return true;
    }

    private static boolean isMaceCoolingDown(ServerPlayerEntity bot) {
        return bot.getItemCooldownManager().isCoolingDown(Items.MACE.getDefaultStack())
            || isOnCooldown(bot.getUuid());
    }

    /**
     * Dragon-only wind-charge mace setup. It may start only while the dragon is
     * sitting/perching; an already-started launch is allowed to finish safely.
     */
    public static boolean tickDragonPerch(ServerPlayerEntity bot, EnderDragonEntity dragon,
                                          long tick, MinecraftServer server, boolean perching) {
        if (bot == null || dragon == null || !bot.isAlive()) return false;
        DragonMaceState state = DRAGON_MACE.get(bot.getUuid());
        if (state == null) {
            if (!perching || bot.isUsingItem() || isMaceCoolingDown(bot)
                || !has(bot, Items.MACE) || !has(bot, Items.WIND_CHARGE)
                || bot.squaredDistanceTo(dragon) > 64.0 || !bot.isOnGround()) return false;
            state = new DragonMaceState();
            state.phase = 0;
            state.actionTick = tick + 1;
            state.dragon = dragon.getUuid();
            DRAGON_MACE.put(bot.getUuid(), state);
            faceDown(bot);
            equip(bot, server, Items.WIND_CHARGE);
            return true;
        }

        Entity found = bot.getEntityWorld().getEntity(state.dragon);
        if (!(found instanceof EnderDragonEntity target) || !target.isAlive()) {
            DRAGON_MACE.remove(bot.getUuid());
            equipBestSword(bot, server);
            return false;
        }
        if (state.phase == 0) {
            if (tick < state.actionTick) return true;
            if (!bot.isOnGround() || !bot.getMainHandStack().isOf(Items.WIND_CHARGE)) {
                DRAGON_MACE.remove(bot.getUuid());
                return false;
            }
            faceDown(bot);
            bot.jump();
            bot.interactionManager.interactItem(bot, bot.getEntityWorld(), bot.getMainHandStack(), Hand.MAIN_HAND);
            state.phase = 1;
            state.actionTick = tick + 1;
            return true;
        }
        if (state.phase == 1) {
            if (tick > state.actionTick + 50L) {
                DRAGON_MACE.remove(bot.getUuid());
                equipBestSword(bot, server);
                return false;
            }
            if (!state.axeEquipped && tick >= state.actionTick) {
                equip(bot, server, Items.IRON_AXE, Items.DIAMOND_AXE, Items.NETHERITE_AXE,
                    Items.WOODEN_AXE, Items.STONE_AXE, Items.GOLDEN_AXE);
                state.axeEquipped = true;
            }
            if (!bot.isOnGround() && bot.getVelocity().y < 0.0
                && bot.fallDistance >= 1.6f && bot.squaredDistanceTo(target) <= 9.0) {
                face(bot, target);
                heroAttack(bot, target, server);
                state.phase = 2;
                state.actionTick = tick + 1;
            }
            return true;
        }
        if (state.phase == 2) {
            if (tick < state.actionTick) return true;
            if (bot.isOnGround() || bot.getVelocity().y >= 0.0 || bot.squaredDistanceTo(target) > 9.0
                || isMaceCoolingDown(bot)) {
                DRAGON_MACE.remove(bot.getUuid());
                equipBestSword(bot, server);
                return false;
            }
            // The axe hit was issued on the previous tick. Switch to the mace
            // and issue its attack now; do not add a second idle tick to the slam.
            equip(bot, server, Items.MACE);
            if (!bot.isOnGround() && bot.getVelocity().y < 0.0
                && bot.squaredDistanceTo(target) <= 9.0 && bot.getMainHandStack().isOf(Items.MACE)
                && !isMaceCoolingDown(bot) && bot.fallDistance > 1.5f) {
                face(bot, target);
                heroAttack(bot, target, server);
            }
            DRAGON_MACE.remove(bot.getUuid());
            equipBestSword(bot, server);
            return false;
        }
        return true;
    }

    public static void resetDragonPerch(ServerPlayerEntity bot, MinecraftServer server) {
        if (bot == null) return;
        if (DRAGON_MACE.remove(bot.getUuid()) != null) equipBestSword(bot, server);
    }

    public static boolean tick(ServerPlayerEntity bot, LivingEntity currentTarget, long tick, MinecraftServer server) {
        if (bot == null || !bot.isAlive()) return false;
        UUID id = bot.getUuid();
        Combo combo = COMBOS.get(id);
        if (isCobwebbed(bot)) {
            if (combo != null) finish(bot, server);
            return false;
        }

        if (combo != null) {
            if (combo.phase == 1) {
                // A wind-charge setup that is interrupted or never launches must not
                // hold the entire combat loop hostage indefinitely.
                if (!combo.started && tick - combo.startedAt > 12L) {
                    finish(bot, server);
                    return false;
                }
                if (combo.started && tick - combo.startedAt > 45L) {
                    finish(bot, server);
                    return false;
                }
                if (!combo.started) {
                    if (tick < combo.actionAt) return true;
                    if (!combo.aimedDown) {
                        // Give the downward rotation and hotbar selection a full server tick
                        // to reach the client before the jump/throw input is issued.
                        faceDown(bot);
                        equip(bot, Items.WIND_CHARGE, server);
                        combo.aimedDown = true;
                        combo.actionAt = tick + 1;
                        return true;
                    }
                    if (tick < combo.actionAt) return true;
                    // Never spend the wind charge while airborne; wait until grounded.
                    if (!bot.isOnGround()) return true;
                    faceDown(bot);
                    bot.addStatusEffect(new StatusEffectInstance(StatusEffects.JUMP_BOOST, 8, 4, true, false, false));
                    // Jump and release the wind charge in this same tick, after the
                    // bot has already spent a tick fully looking at the ground.
                    if (bot.isOnGround()) bot.jump();
                    var windChargeResult = bot.interactionManager.interactItem(
                        bot, bot.getEntityWorld(), bot.getMainHandStack(), Hand.MAIN_HAND);
                    combo.windChargeUsed = windChargeResult.isAccepted();
                    if (!combo.windChargeUsed) {
                        finish(bot, server);
                        return false;
                    }
                    combo.started = true;
                    combo.startedAt = tick;
                    return true;
                }
                if (tick == combo.startedAt + 1) {
                    // After launching, briefly select a zero/fast-cooldown item before
                    // the falling punish. Empty hand is preferred; otherwise use a block
                    // or a spare wind charge. Do not expose the axe until the hit window.
                    equipFastCooldownItem(bot);
                    bot.removeStatusEffect(StatusEffects.JUMP_BOOST);
                }
                // Hold position during the wind-charge setup to maximize vertical launch height.
                if (tick <= combo.startedAt + 2) {
                    Vec3d velocity = bot.getVelocity();
                    bot.setVelocity(0.0, velocity.y, 0.0);
                    bot.setSprinting(false);
                }
                Entity entity = combo.target == null ? null : bot.getEntityWorld().getEntity(combo.target);
                LivingEntity target = entity instanceof LivingEntity living && living.isAlive() ? living : null;
                if (target != null && combo.windChargeUsed && tick >= combo.startedAt + 3) {
                    face(bot, target);
                    moveForward(bot, target);
                }
                // Axe hit first while falling within 3 blocks; mace follows on separate ticks.
                if (combo.windChargeUsed && target != null && tick >= combo.startedAt + 3
                    && !bot.isOnGround() && bot.getVelocity().y < 0.0
                    && bot.fallDistance > 1.5f && bot.squaredDistanceTo(target) <= 9.0) {
                    face(bot, target);
                    if (isShielding(target)) {
                        // Only use the axe-first shield-break sequence against a real active shield.
                        equip(bot, server, Items.IRON_AXE, Items.DIAMOND_AXE, Items.NETHERITE_AXE,
                            Items.WOODEN_AXE, Items.STONE_AXE, Items.GOLDEN_AXE);
                        if (!Registries.ITEM.getId(bot.getMainHandStack().getItem()).getPath().endsWith("_axe")) {
                            equipBestSword(bot, server);
                        }
                        heroAttack(bot, target, server);
                        combo.phase = 2;
                    } else {
                        // No shield to disable: use the mace directly for the falling smash.
                        // Select it now and strike on the next server tick while still falling.
                        equip(bot, Items.MACE, server);
                        combo.phase = 6;
                        combo.actionAt = tick + 1;
                    }
                    if (combo.phase == 2) combo.actionAt = tick + 1;
                } else if (bot.isOnGround() && tick > combo.startedAt + 2) {
                    finish(bot, server);
                }
                return true;
            }
            if (combo.phase == 2) {
                // The axe hit happened on the previous tick. Equip the mace now,
                // then give the hotbar change exactly one full tick to apply.
                if (tick >= combo.actionAt) {
                    Entity entity = combo.target == null ? null : bot.getEntityWorld().getEntity(combo.target);
                    if (entity instanceof LivingEntity target && isCombatTargetAllowed(target)
                        && target.isAlive() && !isMaceCoolingDown(bot) && has(bot, Items.MACE)
                        && bot.squaredDistanceTo(target) <= 9.0) {
                        // Axe hit was the previous tick. Switch to the mace and
                        // issue the second attack on this tick, matching the one-tick
                        // axe-to-mace stun-slam window instead of waiting an extra tick.
                        if (!combo.maceSwitchStarted) {
                            equip(bot, Items.MACE, server);
                            combo.maceSwitchStarted = true;
                        }
                        if (bot.getMainHandStack().isOf(Items.MACE)
                            && !bot.isOnGround() && bot.getVelocity().y < 0.0
                            && bot.fallDistance > 1.5f) {
                            face(bot, target);
                            heroAttack(bot, target, server);
                            combo.phase = 3;
                        } else if (bot.isOnGround() || tick - combo.startedAt > 18L
                            || bot.squaredDistanceTo(target) > 9.0) {
                            combo.phase = 3;
                        }
                    } else {
                        combo.phase = 3;
                    }
                }
                return true;
            }
            if (combo.phase == 6) {
                // One and only one mace attack, exactly one tick after equipping it.
                if (tick >= combo.actionAt) {
                    Entity entity = combo.target == null ? null : bot.getEntityWorld().getEntity(combo.target);
                    if (entity instanceof LivingEntity target && isCombatTargetAllowed(target)
                        && target.isAlive() && bot.squaredDistanceTo(target) <= 9.0
                        && bot.getMainHandStack().isOf(Items.MACE) && !isMaceCoolingDown(bot)
                        && !bot.isOnGround() && bot.getVelocity().y < 0.0 && bot.fallDistance >= 1.6f) {
                        face(bot, target);
                        heroAttack(bot, target, server);
                    }
                    combo.phase = 3;
                }
                return true;
            }
            if (combo.phase == 4) {
                if (tick >= combo.actionAt) {
                    Entity entity = combo.target == null ? null : bot.getEntityWorld().getEntity(combo.target);
                    if (entity instanceof LivingEntity target && isCombatTargetAllowed(target)
                        && target.isAlive() && bot.squaredDistanceTo(target) <= 9.0) {
                        equip(bot, server, Items.IRON_AXE, Items.DIAMOND_AXE, Items.NETHERITE_AXE);
                        face(bot, target);
                        heroAttack(bot, target, server);
                        combo.phase = 5;
                        combo.actionAt = tick + 1;
                    } else {
                        combo.phase = 3;
                    }
                }
                return true;
            }
            if (combo.phase == 5) {
                if (tick >= combo.actionAt) {
                    Entity entity = combo.target == null ? null : bot.getEntityWorld().getEntity(combo.target);
                    if (entity instanceof LivingEntity target && isCombatTargetAllowed(target)
                        && target.isAlive() && bot.squaredDistanceTo(target) <= 9.0
                        && !isMaceCoolingDown(bot) && has(bot, Items.MACE)) {
                        if (!combo.maceSwitchStarted) {
                            equip(bot, Items.MACE, server);
                            combo.maceSwitchStarted = true;
                            combo.actionAt = tick + 1L;
                            return true;
                        }
                        if (tick < combo.actionAt) return true;
                        // One-tick equip settle before the falling-hit check.
                        if (!bot.getMainHandStack().isOf(Items.MACE)) return true;
                        if (!bot.isOnGround() && bot.getVelocity().y < 0.0
                            && bot.fallDistance > 1.5f) {
                            face(bot, target);
                            heroAttack(bot, target, server);
                            equipBestSword(bot, server);
                            combo.phase = 3;
                        } else if (bot.isOnGround() || tick - combo.startedAt > 18L
                            || bot.squaredDistanceTo(target) > 9.0) {
                            equipBestSword(bot, server);
                            combo.phase = 3;
                        }
                    } else {
                        equipBestSword(bot, server);
                        combo.phase = 3;
                    }
                }
                return true;
            }
            if (combo.phase == 8) {
                if (tick >= combo.actionAt) {
                    bot.clearActiveItem();
                    Entity entity = combo.target == null ? null : bot.getEntityWorld().getEntity(combo.target);
                    if (entity instanceof LivingEntity target && isCombatTargetAllowed(target)
                        && target.isAlive() && !isMaceCoolingDown(bot)) {
                        equip(bot, Items.MACE, server);
                        face(bot, target);
                        combo.phase = 9;
                        combo.actionAt = tick + 1;
                    } else {
                        combo.phase = 3;
                    }
                }
                return true;
            }
            if (combo.phase == 9) {
                if (tick >= combo.actionAt) {
                    Entity entity = combo.target == null ? null : bot.getEntityWorld().getEntity(combo.target);
                    if (entity instanceof LivingEntity target && isCombatTargetAllowed(target)
                        && target.isAlive() && bot.squaredDistanceTo(target) <= 16.0
                        && !isMaceCoolingDown(bot)) {
                        if (!bot.getMainHandStack().isOf(Items.MACE)) {
                            equip(bot, Items.MACE, server);
                            combo.actionAt = tick + 1;
                            return true;
                        }
                        if (!bot.isOnGround() && bot.getVelocity().y < 0.0 && bot.fallDistance >= 3.0f) {
                            face(bot, target);
                            heroAttack(bot, target, server);
                        } else if (!bot.isOnGround() && bot.getVelocity().y < 0.0) {
                            face(bot, target);
                            return true;
                        }
                    }
                    combo.phase = 3;
                }
                return true;
            }
            if (combo.phase == 7) {
                if (tick >= combo.actionAt) {
                    Entity entity = combo.target == null ? null : bot.getEntityWorld().getEntity(combo.target);
                    if (entity instanceof LivingEntity target && isCombatTargetAllowed(target)
                        && target.isAlive() && bot.squaredDistanceTo(target) <= 16.0
                        && !isMaceCoolingDown(bot)) {
                        face(bot, target);
                        heroAttack(bot, target, server);
                    }
                    finish(bot, server);
                }
                return true;
            }
            if (combo.phase == 3) {
                Entity entity = combo.target == null ? null : bot.getEntityWorld().getEntity(combo.target);
                if (combo.windChargeUsed && entity instanceof LivingEntity target && target.isAlive()) {
                    face(bot, target);
                    moveForward(bot, target);
                }
                if (bot.isOnGround()) {
                    finish(bot, server);
                    return false;
                }
                return true;
            }
        }

        if (!isCombatTargetAllowed(currentTarget) || !has(bot, Items.MACE)) return false;

        // Occasionally abandon the assigned opponent for a nearby vulnerable enemy.
        // Only scan while this bot's mace is ready; a cooldown makes the detour pointless.
        LivingEntity thirdPartyTarget = !isMaceCoolingDown(bot) && has(bot, Items.WIND_CHARGE)
            ? chooseLowHealthThirdPartyTarget(bot, currentTarget, tick) : null;
        boolean thirdPartyLowHealthTarget = thirdPartyTarget != null;
        LivingEntity target = thirdPartyLowHealthTarget
            ? thirdPartyTarget : chooseTarget(bot, currentTarget, tick);
        if (target == null) return false;

        // Opportunistic falling hit: if the bot is already dropping into melee range,
        // swap to mace for exactly one strike, then immediately restore its sword.
        // This does not require a wind charge, but never bypasses either cooldown.
        // Opportunistic mace from a genuine 6+ block fall: select within 3 blocks,
        // wait one tick for the hotbar change, then attack once.
        if (!isMaceCoolingDown(bot) && !bot.isOnGround() && bot.getVelocity().y < 0.0
            && bot.fallDistance >= 6.0f && bot.squaredDistanceTo(target) <= 9.0
            && !isShielding(target)) {
            equip(bot, Items.MACE, server);
            face(bot, target);
            Combo fallingHit = new Combo();
            fallingHit.phase = 7;
            fallingHit.actionAt = tick + 1;
            fallingHit.target = target.getUuid();
            fallingHit.previousYaw = bot.getYaw();
            fallingHit.previousPitch = bot.getPitch();
            COMBOS.put(id, fallingHit);
            return true;
        }

        // A zero-second configured cooldown allows occasional surprise launches,
        // not a perfectly repetitive wind-charge combo every single tick.
        long nextRandom = NEXT_RANDOM_OPPORTUNITY.getOrDefault(id, 0L);
        boolean randomWindow = bot.squaredDistanceTo(target) <= 64.0 && tick >= nextRandom;
        if (randomWindow) {
            NEXT_RANDOM_OPPORTUNITY.put(id, tick + 20L
                + java.util.concurrent.ThreadLocalRandom.current().nextInt(41));
        }
        boolean noCooldownSpam = randomWindow;
        if (!isMaceOpportunity(target) && !thirdPartyLowHealthTarget && !noCooldownSpam) return false;
        if (!has(bot, Items.WIND_CHARGE)) return false;

        // No bluffing through cooldown: once a mace has been used, a new combo is forbidden.
        if (isMaceCoolingDown(bot)) return false;

        Combo next = new Combo();
        next.phase = 1;
        next.startedAt = tick;
        next.target = target.getUuid();
        next.previousYaw = bot.getYaw();
        next.previousPitch = bot.getPitch();
        next.windChargeUsed = false;
        long reactionDelay = countNearbyPlayers(bot) >= 2
            ? 10L + java.util.concurrent.ThreadLocalRandom.current().nextInt(31) : 0L;
        next.actionAt = tick + reactionDelay;
        COMBOS.put(id, next);
        return true;
    }

    private static LivingEntity chooseLowHealthThirdPartyTarget(ServerPlayerEntity bot,
                                                                      LivingEntity currentTarget, long tick) {
        UUID botId = bot.getUuid();
        long nextScan = NEXT_LOW_HEALTH_SCAN.getOrDefault(botId, 0L);
        if (tick < nextScan) return null;
        NEXT_LOW_HEALTH_SCAN.put(botId, tick + 20L);

        // Make this a sometimes-play rather than a guaranteed target switch.
        if (java.util.concurrent.ThreadLocalRandom.current().nextFloat() >= 0.25f) return null;

        for (var iterator = LOW_HEALTH_ASSIGNMENTS.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            LowHealthAssignment assignment = entry.getValue();
            Entity assignedBot = bot.getEntityWorld().getEntity(assignment.botId());
            if (tick >= assignment.expiresAt() || !(assignedBot instanceof ServerPlayerEntity player)
                || !player.isAlive()) iterator.remove();
        }

        PlayerEntity candidate = bot.getEntityWorld().getPlayers().stream()
            .filter(player -> player != bot && player != currentTarget)
            .filter(MaceController::isCombatTargetAllowed)
            .filter(player -> !bot.isTeammate(player))
            .filter(player -> player.getHealth() <= 14.0f)
            .filter(player -> bot.squaredDistanceTo(player) <= 64.0)
            // Do not commit to a mace detour through walls or other solid obstacles.
            .filter(bot::canSee)
            .filter(player -> {
                LowHealthAssignment assignment = LOW_HEALTH_ASSIGNMENTS.get(player.getUuid());
                return assignment == null || assignment.botId().equals(botId);
            })
            .min(java.util.Comparator.comparingDouble(player ->
                bot.squaredDistanceTo(player) + player.getHealth() * 0.25))
            .orElse(null);

        if (candidate == null) return null;
        LOW_HEALTH_ASSIGNMENTS.put(candidate.getUuid(), new LowHealthAssignment(botId, tick + 60L));
        return candidate;
    }

    private static int countNearbyPlayers(ServerPlayerEntity bot) {
        return (int) bot.getEntityWorld().getPlayers().stream()
            .filter(player -> player != bot && player.isAlive() && bot.squaredDistanceTo(player) <= 64.0)
            .count();
    }

    private static LivingEntity chooseTarget(ServerPlayerEntity bot, LivingEntity preferred, long tick) {
        TargetChoice cached = TARGET_CHOICES.get(bot.getUuid());
        if (cached != null && tick - cached.checkedTick() < 4L) {
            Entity entity = bot.getEntityWorld().getEntity(cached.targetId());
            if (entity instanceof LivingEntity living && isCombatTargetAllowed(living)
                && living.isAlive() && !bot.isTeammate(living)) return living;
        }
        var nearby = bot.getEntityWorld().getPlayers().stream()
            .filter(player -> player != bot && isCombatTargetAllowed(player) && !bot.isTeammate(player)
                && bot.squaredDistanceTo(player) <= 64.0)
            .toList();
        LivingEntity selected = nearby.size() < 2 ? preferred
            : nearby.stream().min((a, b) -> Double.compare(vulnerability(bot, a), vulnerability(bot, b)))
                .map(player -> (LivingEntity) player).orElse(preferred);
        if (selected != null) TARGET_CHOICES.put(bot.getUuid(), new TargetChoice(selected.getUuid(), tick));
        else TARGET_CHOICES.remove(bot.getUuid());
        return selected;
    }

    private static double vulnerability(ServerPlayerEntity bot, PlayerEntity target) {
        double score = target.getHealth() * 10.0 + Math.sqrt(bot.squaredDistanceTo(target));
        if (isCobwebbed(target)) score -= 1000.0;
        if (holdsGoldenApple(target)) score -= 100.0;
        return score;
    }

    private static boolean isMaceOpportunity(LivingEntity target) {
        // Eating is only a punish window when the opponent is already at six hearts or less.
        boolean lowHealthEat = target.getHealth() <= 12.0f && holdsGoldenApple(target);
        return target.getHealth() <= 8.0f || lowHealthEat || isCobwebbed(target)
            || isStandingOnPressurePlate(target) || hasShieldDisabled(target) || isShielding(target);
    }

    private static boolean isStandingOnPressurePlate(LivingEntity target) {
        if (target == null || !target.isAlive()) return false;
        var world = target.getEntityWorld();
        var feet = target.getBlockPos();
        return net.minecraft.registry.Registries.BLOCK.getId(world.getBlockState(feet).getBlock())
                .getPath().endsWith("pressure_plate")
            || net.minecraft.registry.Registries.BLOCK.getId(world.getBlockState(feet.down()).getBlock())
                .getPath().endsWith("pressure_plate");
    }

    private static boolean hasShieldDisabled(LivingEntity target) {
        return target instanceof PlayerEntity player
            && player.getItemCooldownManager().isCoolingDown(Items.SHIELD.getDefaultStack());
    }

    private static boolean holdsGoldenApple(LivingEntity target) {
        // Only count an actual eating animation, never an apple merely held in either hand.
        return target.isUsingItem() && (target.getActiveItem().isOf(Items.GOLDEN_APPLE)
            || target.getActiveItem().isOf(Items.ENCHANTED_GOLDEN_APPLE));
    }

    private static boolean isCobwebbed(LivingEntity target) {
        var world = target.getEntityWorld();
        var feet = target.getBlockPos();
        return world.getBlockState(feet).isOf(net.minecraft.block.Blocks.COBWEB)
            || world.getBlockState(feet.up()).isOf(net.minecraft.block.Blocks.COBWEB)
            || world.getBlockState(net.minecraft.util.math.BlockPos.ofFloored(target.getEyePos())).isOf(net.minecraft.block.Blocks.COBWEB);
    }

    private static boolean isShielding(LivingEntity target) {
        return target.isBlocking() || (target.isUsingItem() && target.getActiveItem().isOf(Items.SHIELD));
    }

    private static int findBaitFoodSlot(ServerPlayerEntity bot) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            var stack = bot.getInventory().getStack(i);
            if (stack.isEmpty()) continue;
            var item = stack.getItem();
            if (item == Items.GOLDEN_APPLE || item == Items.ENCHANTED_GOLDEN_APPLE
                || item == Items.COOKED_BEEF || item == Items.COOKED_PORKCHOP
                || item == Items.COOKED_CHICKEN || item == Items.COOKED_MUTTON
                || item == Items.BREAD || item == Items.GOLDEN_CARROT
                || item == Items.BAKED_POTATO || item == Items.CARROT
                || item == Items.APPLE) return i;
        }
        return -1;
    }

    private static boolean hasAnyAxe(ServerPlayerEntity bot) {
        return has(bot, Items.WOODEN_AXE) || has(bot, Items.STONE_AXE) || has(bot, Items.IRON_AXE)
            || has(bot, Items.GOLDEN_AXE) || has(bot, Items.DIAMOND_AXE) || has(bot, Items.NETHERITE_AXE);
    }

    private static boolean isCombatTargetAllowed(LivingEntity target) {
        if (target == null || !target.isAlive()) return false;
        if (target instanceof ServerPlayerEntity player) {
            net.minecraft.world.GameMode mode = player.interactionManager.getGameMode();
            return mode != net.minecraft.world.GameMode.CREATIVE && mode != net.minecraft.world.GameMode.SPECTATOR;
        }
        return true;
    }

    private static boolean has(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int i = 0; i < bot.getInventory().size(); i++) if (bot.getInventory().getStack(i).isOf(item)) return true;
        return false;
    }

    private static void equipFastCooldownItem(ServerPlayerEntity bot) {
        // An empty hotbar slot is the fastest option (fist/no item cooldown).
        for (int slot = 0; slot < 9; slot++) {
            if (bot.getInventory().getStack(slot).isEmpty()) {
                bot.getInventory().setSelectedSlot(slot);
                return;
            }
        }
        // Otherwise use a block, then a spare wind charge, before the axe is needed.
        for (int slot = 0; slot < 9; slot++) {
            if (bot.getInventory().getStack(slot).getItem() instanceof net.minecraft.item.BlockItem) {
                bot.getInventory().setSelectedSlot(slot);
                return;
            }
        }
        for (int slot = 0; slot < 9; slot++) {
            if (bot.getInventory().getStack(slot).isOf(Items.WIND_CHARGE)) {
                bot.getInventory().setSelectedSlot(slot);
                return;
            }
        }
    }

    private static void equip(ServerPlayerEntity bot, net.minecraft.item.Item... items) {
        for (net.minecraft.item.Item item : items) {
            for (int slot = 0; slot < bot.getInventory().size(); slot++) {
                if (!bot.getInventory().getStack(slot).isOf(item)) continue;
                if (slot >= 9) {
                    bot.getInventory().swapSlotWithHotbar(slot);
                    slot = bot.getInventory().getSelectedSlot();
                }
                bot.getInventory().setSelectedSlot(slot);
                return;
            }
        }
    }

    private static void equip(ServerPlayerEntity bot, MinecraftServer server, net.minecraft.item.Item... items) {
        for (net.minecraft.item.Item item : items) {
            boolean found = has(bot, item);
            if (found) {
                equip(bot, item, server);
                return;
            }
        }
    }

    private static void equip(ServerPlayerEntity bot, net.minecraft.item.Item item, MinecraftServer server) {
        int slot = -1;
        for (int i = 0; i < bot.getInventory().size(); i++) if (bot.getInventory().getStack(i).isOf(item)) { slot = i; break; }
        if (slot < 0) return;
        if (slot >= 9) {
            bot.getInventory().swapSlotWithHotbar(slot);
            slot = bot.getInventory().getSelectedSlot();
        }
        bot.getInventory().setSelectedSlot(slot);
    }

    private static void heroAttack(ServerPlayerEntity bot, LivingEntity target, MinecraftServer server) {
        boolean executed = false;
        try {
            executed = server.getCommandManager().getDispatcher().execute(
                "player " + bot.getName().getString() + " attack once", server.getCommandSource()) > 0;
        } catch (Exception ignored) { }
        if (!executed) {
            bot.attack(target);
            bot.swingHand(Hand.MAIN_HAND);
        }
    }

    private static void moveForward(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d direction = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
        direction = new Vec3d(direction.x, 0.0, direction.z);
        if (direction.lengthSquared() < 1.0E-5) return;
        direction = direction.normalize();
        bot.setSprinting(true);
        // Keep vertical launch/fall velocity intact while driving horizontally toward the opponent.
        bot.setVelocity(direction.x * 0.42, bot.getVelocity().y, direction.z * 0.42);
    }

    private static void faceDown(ServerPlayerEntity bot) {
        // Nearly straight down, with a tiny forward component so the charge
        // launches just ahead of the bot instead of wasting the throw directly below.
        bot.setPitch(85.0f);
        bot.setHeadYaw(bot.getYaw());
    }

    private static void face(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d from = bot.getEyePos(), to = target.getEyePos();
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        float yaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * 180.0 / Math.PI);
        bot.setYaw(MathHelper.wrapDegrees(yaw));
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
    }

    private static void finish(ServerPlayerEntity bot, MinecraftServer server) {
        bot.removeStatusEffect(StatusEffects.JUMP_BOOST);
        // Do not restore the pre-combo rotation: it may be the downward wind-charge
        // setup angle or a stale retreat angle. Reacquire the combo target instead.
        Combo combo = COMBOS.get(bot.getUuid());
        Entity entity = combo == null || combo.target == null
            ? null : bot.getEntityWorld().getEntity(combo.target);
        if (entity instanceof LivingEntity target && target.isAlive()) face(bot, target);
        equipBestSword(bot, server);
        COMBOS.remove(bot.getUuid());
    }

    private static void equipBestSword(ServerPlayerEntity bot, MinecraftServer server) {
        int bestSlot = -1, bestScore = -1;
        for (int i = 0; i < bot.getInventory().size(); i++) {
            var stack = bot.getInventory().getStack(i);
            if (stack.isEmpty()) continue;
            String path = Registries.ITEM.getId(stack.getItem()).getPath();
            if (!path.endsWith("_sword")) continue;
            int score = (path.startsWith("netherite_") ? 6 : path.startsWith("diamond_") ? 5
                : path.startsWith("iron_") ? 4 : path.startsWith("stone_") ? 3 : 1) * 1000;
            if (score > bestScore) { bestScore = score; bestSlot = i; }
        }
        if (bestSlot >= 0) equip(bot, bot.getInventory().getStack(bestSlot).getItem(), server);
    }
}
