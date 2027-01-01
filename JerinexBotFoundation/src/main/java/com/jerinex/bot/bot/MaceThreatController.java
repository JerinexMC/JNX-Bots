package com.jerinex.bot.bot;

import com.jerinex.bot.config.BotConfig;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.entity.projectile.WindChargeEntity;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Detects the short vertical window in which a wind-charge launch can become a mace slam. */
public final class MaceThreatController {
    private static final long WIND_CHARGE_MEMORY_MS = 4_000L;
    private static final long DEFENSE_COOLDOWN_MS = 5_000L;
    private static final Map<UUID, Long> LAST_WIND_CHARGE = new HashMap<>();
    // Per-defender cooldown prevents repeated launches from restarting the same reaction.
    private static final Map<UUID, Long> LAST_DEFENSE_TRIGGER = new HashMap<>();
    private static final Map<UUID, UUID> ACTIVE_THREATS = new HashMap<>();
    // Surprise drops do not have a wind-charge timestamp; remember their threat type while defending.
    private static final Set<UUID> SURPRISE_THREATS = new HashSet<>();
    private static final Map<UUID, Integer> DEFENSE_MODES = new HashMap<>();
    private static final Map<UUID, Long> DEFENSE_MODE_START_TICK = new HashMap<>();
    private static final Map<UUID, Integer> CHARGE_SOURCE_SLOTS = new HashMap<>();
    private static final Map<UUID, Integer> PREVIOUS_HOTBAR_SLOTS = new HashMap<>();
    private static final Map<UUID, Long> LAST_SCAN_TICK = new HashMap<>();

    private MaceThreatController() {}

    public static void onWindChargeLaunched(WindChargeEntity projectile) {
        if (projectile == null || !projectile.isAlive()) return;
        Entity owner = projectile.getOwner();
        if (owner instanceof ServerPlayerEntity player
            && BotManager.get(player.getName().getString()) == null) {
            // Only real players can start a mace threat. A bot's defensive windcharge
            // must never become another bot's trigger (prevents chain reactions).
            LAST_WIND_CHARGE.put(player.getUuid(), System.currentTimeMillis());
        }
    }

    public static boolean isActive(ServerPlayerEntity bot) {
        if (bot == null) return false;
        UUID opponentId = ACTIVE_THREATS.get(bot.getUuid());
        if (opponentId == null) return false;
        Entity entity = bot.getEntityWorld().getEntity(opponentId);
        return entity instanceof PlayerEntity opponent && isEligibleOpponent(opponent)
            && hasMace(opponent) && !opponent.isOnGround()
            && !opponent.getItemCooldownManager().isCoolingDown(Items.MACE.getDefaultStack());
    }

    /** Returns true while an opponent's recent wind-charge launch is a credible mace threat. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity currentTarget, long tick) {
        if (bot == null || !bot.isAlive()) return false;
        UUID botId = bot.getUuid();
        if (isInsideCobweb(bot)) {
            if (ACTIVE_THREATS.containsKey(botId)) finishThreat(bot);
            return false;
        }
        UUID opponentId = ACTIVE_THREATS.get(botId);
        PlayerEntity opponent = null;
        if (opponentId != null) {
            Entity entity = bot.getEntityWorld().getEntity(opponentId);
            if (entity instanceof PlayerEntity player && isEligibleOpponent(player)) opponent = player;
        }

        if (opponent == null) {
            ACTIVE_THREATS.remove(botId);
            SURPRISE_THREATS.remove(botId);
            long now = System.currentTimeMillis();
            long lastDefense = LAST_DEFENSE_TRIGGER.getOrDefault(botId, 0L);
            if (now - lastDefense < DEFENSE_COOLDOWN_MS) return false;
            long lastScan = LAST_SCAN_TICK.getOrDefault(botId, Long.MIN_VALUE / 2);
            if (tick - lastScan < 8) return false;
            LAST_SCAN_TICK.put(botId, tick);
            opponent = bot.getEntityWorld().getPlayers().stream()
                .filter(MaceThreatController::isEligibleOpponent)
                .filter(player -> BotManager.get(player.getName().getString()) == null)
                .filter(player -> !bot.isTeammate(player))
                .filter(player -> horizontalDistanceSquared(bot, player) <= 36.0)
                .filter(player -> !player.getItemCooldownManager().isCoolingDown(Items.MACE.getDefaultStack()))
                .filter(player -> isRecentWindChargeThreat(player) || isSurpriseMaceDropThreat(bot, player))
                .min(java.util.Comparator.comparingDouble(player -> horizontalDistanceSquared(bot, player)))
                .orElse(null);
            if (opponent == null) return false;
            opponentId = opponent.getUuid();
            ACTIVE_THREATS.put(botId, opponentId);
            if (!isRecentWindChargeThreat(opponent)) SURPRISE_THREATS.add(botId);
            LAST_DEFENSE_TRIGGER.put(botId, now);
            int mode;
            if (bot.getHealth() >= 12.0f) {
                // Six hearts or more: shield, upward wind-charge, or retreat if neither is available.
                mode = hasItem(bot, Items.SHIELD) && java.util.concurrent.ThreadLocalRandom.current().nextFloat() < 0.70f
                    ? 0 : hasItem(bot, Items.WIND_CHARGE) && !isInsideCobweb(bot) ? 1 : 3;
            } else {
                // Six hearts or lower: choose shield, web bubble, or emergency retreat.
                int[] choices = {0, 2, 3};
                mode = choices[java.util.concurrent.ThreadLocalRandom.current().nextInt(choices.length)];
                if (mode == 0 && !hasItem(bot, Items.SHIELD)) mode = 2;
                if (mode == 2 && !hasItem(bot, Items.COBWEB)) mode = 3;
            }
            DEFENSE_MODES.put(botId, mode);
            DEFENSE_MODE_START_TICK.put(botId, tick);
        }

        // Keep defending until the opponent lands, the launch window expires, or the mace is cooling down.
        long launchedAt = LAST_WIND_CHARGE.getOrDefault(opponentId, 0L);
        boolean surpriseThreat = SURPRISE_THREATS.contains(botId);
        boolean threatExpired = surpriseThreat
            ? opponent.isOnGround()
            : System.currentTimeMillis() - launchedAt > WIND_CHARGE_MEMORY_MS;
        if (opponent.isOnGround() || threatExpired || opponent.getItemCooldownManager().isCoolingDown(Items.MACE.getDefaultStack())
            || horizontalDistanceSquared(bot, opponent) > 36.0) {
            finishThreat(bot);
            return false;
        }

        int mode = DEFENSE_MODES.getOrDefault(botId, 0);
        if (mode == 3) faceThreatWhileRetreating(bot, opponent);
        else faceThreatSlowly(bot, opponent);
        if (mode == 0 && hasItem(bot, Items.SHIELD)) {
            if (bot.getItemCooldownManager().isCoolingDown(Items.SHIELD.getDefaultStack())
                || !equipShieldInOffhand(bot)) {
                mode = hasItem(bot, Items.WIND_CHARGE) && !isInsideCobweb(bot) ? 1 : 3;
                DEFENSE_MODES.put(botId, mode);
            } else {
                if (!bot.isUsingItem() || !bot.getActiveItem().isOf(Items.SHIELD)) {
                    bot.clearActiveItem();
                    bot.interactionManager.interactItem(bot, bot.getEntityWorld(), bot.getOffHandStack(), Hand.OFF_HAND);
                    if (!bot.isUsingItem() || !bot.getActiveItem().isOf(Items.SHIELD)) runPlayerCommand(bot, "use continuous");
                }
                bot.setSprinting(false);
                bot.forwardSpeed = 0.0f;
                bot.sidewaysSpeed = 0.0f;
                bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
                return true;
            }
        }
        if (mode == 1 && hasItem(bot, Items.WIND_CHARGE) && !isInsideCobweb(bot)) {
            int slot = findItemSlot(bot, Items.WIND_CHARGE);
            if (slot >= 0) {
                int previous = bot.getInventory().getSelectedSlot();
                PREVIOUS_HOTBAR_SLOTS.put(botId, previous);
                if (slot >= 9) {
                    CHARGE_SOURCE_SLOTS.put(botId, slot);
                    bot.getInventory().swapSlotWithHotbar(slot);
                    slot = previous;
                }
                bot.getInventory().setSelectedSlot(slot);
                bot.setPitch(90.0f);
                bot.setHeadYaw(bot.getYaw());
                if (bot.isOnGround()) bot.jump();
                bot.interactionManager.interactItem(bot, bot.getEntityWorld(), bot.getMainHandStack(), Hand.MAIN_HAND);
                DEFENSE_MODES.put(botId, hasItem(bot, Items.SHIELD) ? 0 : 3);
                return true;
            }
        }
        if (mode == 2) {
            if (CobwebController.tickMaceThreatBubble(bot, BotManager.difficulty(bot.getName().getString()), tick)) {
                bot.setSprinting(false);
                bot.forwardSpeed = 0.0f;
                bot.sidewaysSpeed = 0.0f;
                bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
                return true;
            }
            DEFENSE_MODES.put(botId, 3);
            DEFENSE_MODE_START_TICK.put(botId, tick);
            mode = 3;
        }
        if (mode == 3) {
            // Retreat is a short emergency response, not a permanent combat state.
            // After 30 ticks, release movement and let normal PvP reacquire the target.
            if (tick - DEFENSE_MODE_START_TICK.getOrDefault(botId, tick) >= 30L) {
                finishThreat(bot);
                return false;
            }
            // Body faces down the escape lane; head keeps tracking the attacker.
            runPlayerCommand(bot, "move forward");
            runPlayerCommand(bot, "jump continuous");
            return true;
        }
        return true;
    }

    private static boolean isRecentWindChargeThreat(PlayerEntity player) {
        // A launch alone is not a mace threat: the opponent must actually have a mace.
        return hasMace(player) && !player.isOnGround()
            && System.currentTimeMillis() - LAST_WIND_CHARGE.getOrDefault(player.getUuid(), 0L)
                <= WIND_CHARGE_MEMORY_MS;
    }

    /**
     * Detects a visible, falling mace user who is already close enough for a surprise drop.
     * The height check is measured from the first collidable block directly beneath the attacker.
     */
    private static boolean isSurpriseMaceDropThreat(ServerPlayerEntity bot, PlayerEntity attacker) {
        if (attacker.isOnGround() || !hasMace(attacker)) return false;
        if (attacker.getVelocity().y >= -0.05) return false;
        if (bot.squaredDistanceTo(attacker) > 16.0) return false;
        if (!bot.canSee(attacker)) return false;
        return heightAboveGround(attacker) >= 5.0;
    }

    private static double heightAboveGround(PlayerEntity player) {
        var world = player.getEntityWorld();
        int x = MathHelper.floor(player.getX());
        int z = MathHelper.floor(player.getZ());
        int startY = MathHelper.floor(player.getY()) - 1;
        for (int y = startY; y >= world.getBottomY(); y--) {
            var pos = new net.minecraft.util.math.BlockPos(x, y, z);
            var state = world.getBlockState(pos);
            if (!state.getCollisionShape(world, pos).isEmpty()) {
                return player.getY() - (y + state.getCollisionShape(world, pos).getMax(net.minecraft.util.math.Direction.Axis.Y));
            }
        }
        return 0.0;
    }

    private static double horizontalDistanceSquared(Entity first, Entity second) {
        double dx = first.getX() - second.getX();
        double dz = first.getZ() - second.getZ();
        return dx * dx + dz * dz;
    }

    private static boolean hasItem(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        return findItemSlot(bot, item) >= 0;
    }

    private static int findItemSlot(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int slot = 0; slot < Math.min(36, bot.getInventory().size()); slot++) {
            if (bot.getInventory().getStack(slot).isOf(item)) return slot;
        }
        return -1;
    }

    private static boolean isInsideCobweb(ServerPlayerEntity bot) {
        var box = bot.getBoundingBox();
        for (int x = MathHelper.floor(box.minX); x <= MathHelper.floor(box.maxX - 1.0E-7); x++)
            for (int y = MathHelper.floor(box.minY); y <= MathHelper.floor(box.maxY - 1.0E-7); y++)
                for (int z = MathHelper.floor(box.minZ); z <= MathHelper.floor(box.maxZ - 1.0E-7); z++)
                    if (bot.getEntityWorld().getBlockState(new net.minecraft.util.math.BlockPos(x, y, z)).isOf(net.minecraft.block.Blocks.COBWEB))
                        return true;
        return false;
    }

    private static void runPlayerCommand(ServerPlayerEntity bot, String action) {
        try {
            ServerWorld world = (ServerWorld) bot.getEntityWorld();
            world.getServer().getCommandManager().getDispatcher().execute(
                "player " + bot.getName().getString() + " " + action,
                world.getServer().getCommandSource());
        } catch (Exception ignored) { }
    }

    private static void finishThreat(ServerPlayerEntity bot) {
        UUID botId = bot.getUuid();
        UUID opponentId = ACTIVE_THREATS.get(botId);
        Entity threatEntity = opponentId == null ? null : bot.getEntityWorld().getEntity(opponentId);
        if (threatEntity instanceof LivingEntity opponent && opponent.isAlive()) {
            // Re-face the attacker before releasing the defense controller so the
            // next normal combat tick never inherits the backward escape yaw.
            faceThreatImmediately(bot, opponent);
        }
        ACTIVE_THREATS.remove(botId);
        SURPRISE_THREATS.remove(botId);
        DEFENSE_MODES.remove(botId);
        DEFENSE_MODE_START_TICK.remove(botId);
        Integer chargeSource = CHARGE_SOURCE_SLOTS.remove(bot.getUuid());
        Integer previousSlot = PREVIOUS_HOTBAR_SLOTS.remove(bot.getUuid());
        if (chargeSource != null && chargeSource >= 9 && chargeSource < bot.getInventory().size()) {
            bot.getInventory().swapSlotWithHotbar(chargeSource);
        }
        if (previousSlot != null && previousSlot >= 0) bot.getInventory().setSelectedSlot(previousSlot);
        if (bot.isUsingItem() && bot.getActiveItem().isOf(Items.SHIELD)) bot.clearActiveItem();
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        runPlayerCommand(bot, "stop");
    }

    private static boolean isEligibleOpponent(PlayerEntity player) {
        if (player == null || !player.isAlive()) return false;
        if (player instanceof ServerPlayerEntity serverPlayer) {
            net.minecraft.world.GameMode mode = serverPlayer.interactionManager.getGameMode();
            return mode != net.minecraft.world.GameMode.CREATIVE && mode != net.minecraft.world.GameMode.SPECTATOR;
        }
        return true;
    }

    private static boolean equipShieldInOffhand(ServerPlayerEntity bot) {
        if (bot.getOffHandStack().isOf(Items.SHIELD)) return true;
        for (int slot = 0; slot < bot.getInventory().size(); slot++) {
            ItemStack candidate = bot.getInventory().getStack(slot);
            if (!candidate.isOf(Items.SHIELD)) continue;
            ItemStack previous = bot.getOffHandStack().copy();
            ItemStack shield = candidate.copy();
            bot.getInventory().setStack(slot, previous);
            bot.equipStack(EquipmentSlot.OFFHAND, shield);
            return true;
        }
        return false;
    }

    private static boolean hasMace(PlayerEntity player) {
        for (int slot = 0; slot < player.getInventory().size(); slot++) {
            if (player.getInventory().getStack(slot).isOf(Items.MACE)) return true;
        }
        return false;
    }

    private static void faceThreatSlowly(ServerPlayerEntity bot, PlayerEntity opponent) {
        Vec3d from = bot.getEyePos();
        Vec3d to = opponent.getEyePos();
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        bot.setYaw(approach(bot.getYaw(), yaw, 4.0f));
        bot.setHeadYaw(approach(bot.getHeadYaw(), yaw, 5.0f));
        bot.setPitch(approach(bot.getPitch(), pitch, 3.7f));
    }

    private static void faceThreatImmediately(ServerPlayerEntity bot, LivingEntity opponent) {
        Vec3d from = bot.getEyePos();
        Vec3d to = opponent.getEyePos();
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        bot.setYaw(MathHelper.wrapDegrees(yaw));
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
    }

    private static void faceThreatWhileRetreating(ServerPlayerEntity bot, PlayerEntity opponent) {
        Vec3d from = bot.getEyePos();
        Vec3d to = opponent.getEyePos();
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float targetYaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        float escapeYaw = MathHelper.wrapDegrees(targetYaw + 180.0f);
        bot.setYaw(approach(bot.getYaw(), escapeYaw, 8.0f));
        bot.setHeadYaw(approach(bot.getHeadYaw(), targetYaw, 8.0f));
        bot.setPitch(approach(bot.getPitch(), pitch, 5.0f));
    }

    private static float approach(float current, float target, float step) {
        return current + MathHelper.clamp(MathHelper.wrapDegrees(target - current), -step, step);
    }
}
