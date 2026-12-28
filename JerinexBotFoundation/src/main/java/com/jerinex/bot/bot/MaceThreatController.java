package com.jerinex.bot.bot;

import com.jerinex.bot.config.BotConfig;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.entity.projectile.WindChargeEntity;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Detects the short vertical window in which a wind-charge launch can become a mace slam. */
public final class MaceThreatController {
    private static final long WIND_CHARGE_MEMORY_MS = 4_000L;
    private static final Map<UUID, Long> LAST_WIND_CHARGE = new HashMap<>();
    private static final Map<UUID, UUID> ACTIVE_THREATS = new HashMap<>();

    private MaceThreatController() {}

    public static void onWindChargeLaunched(WindChargeEntity projectile) {
        if (projectile == null || !projectile.isAlive()) return;
        Entity owner = projectile.getOwner();
        if (owner instanceof PlayerEntity player) {
            LAST_WIND_CHARGE.put(player.getUuid(), System.currentTimeMillis());
        }
    }

    public static boolean isActive(ServerPlayerEntity bot) {
        if (bot == null) return false;
        UUID opponentId = ACTIVE_THREATS.get(bot.getUuid());
        if (opponentId == null) return false;
        Entity entity = bot.getEntityWorld().getEntity(opponentId);
        return entity instanceof PlayerEntity opponent && isEligibleOpponent(opponent)
            && opponent.getY() - bot.getY() > 4.0
            && !MaceController.isOnCooldown(opponentId);
    }

    /** Returns true while the emergency shield or web-bubble sequence owns the bot. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity currentTarget, long tick) {
        if (bot == null || !bot.isAlive()) return false;

        UUID botId = bot.getUuid();
        UUID opponentId = ACTIVE_THREATS.get(botId);
        PlayerEntity opponent = null;
        if (opponentId != null) {
            Entity entity = bot.getEntityWorld().getEntity(opponentId);
            if (entity instanceof PlayerEntity player && isEligibleOpponent(player)) opponent = player;
        }

        if (opponent == null) {
            ACTIVE_THREATS.remove(botId);
            if (!(currentTarget instanceof PlayerEntity candidate) || !isEligibleOpponent(candidate)
                || candidate.getHealth() < 10.0f || bot.getHealth() > 12.0f
                || candidate.getY() - bot.getY() < 5.0
                || MaceController.isOnCooldown(candidate.getUuid())
                || !hasMace(candidate)) return false;
            long launchedAt = LAST_WIND_CHARGE.getOrDefault(candidate.getUuid(), 0L);
            if (System.currentTimeMillis() - launchedAt > WIND_CHARGE_MEMORY_MS) return false;
            opponent = candidate;
            opponentId = candidate.getUuid();
            ACTIVE_THREATS.put(botId, opponentId);
        }

        // Stop guarding as soon as the opponent is within four vertical blocks,
        // or as soon as their mace is known to be cooling down.
        if (opponent.getY() - bot.getY() <= 4.0 || MaceController.isOnCooldown(opponentId)
            || !hasMace(opponent)) {
            ACTIVE_THREATS.remove(botId);
            return false;
        }

        faceThreatSlowly(bot, opponent);
        boolean shieldEnabled = BotConfig.forBot(bot.getName().getString()).shieldingEnabled;
        boolean shieldReady = shieldEnabled && equipShieldInOffhand(bot)
            && !bot.getItemCooldownManager().isCoolingDown(Items.SHIELD.getDefaultStack());
        if (shieldReady) {
            if (bot.isUsingItem() && !bot.getActiveItem().isOf(Items.SHIELD)) bot.clearActiveItem();
            if (!bot.isUsingItem()) bot.setCurrentHand(Hand.OFF_HAND);
            bot.setSprinting(false);
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
            return true;
        }

        // If shielding is disabled, unavailable, or cooling down, attempt the
        // emergency bubble. Keep control of the bot for the entire threat window
        // even if the kit lacks supplies, rather than letting normal attacks resume.
        CobwebController.tickMaceThreatBubble(
            bot, BotManager.difficulty(bot.getName().getString()), tick);
        bot.setSprinting(false);
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setVelocity(0.0, bot.getVelocity().y, 0.0);
        return true;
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
            bot.getInventory().setStack(slot, previous);
            bot.equipStack(EquipmentSlot.OFFHAND, candidate.copy());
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

    private static float approach(float current, float target, float step) {
        return current + MathHelper.clamp(MathHelper.wrapDegrees(target - current), -step, step);
    }
}
