package com.jerinex.bot.bot;

import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.entity.EquipmentSlot;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Gives a low-health bot a totem before its shield, then lets normal combat/eating
 * resume after the totem is consumed. The pop latch prevents immediately consuming
 * every spare totem while the bot is still in the same dangerous low-health state.
 */
public final class EmergencyTotemController {
    private static final Set<UUID> ARMED = new HashSet<>();
    private static final Set<UUID> POPPED = new HashSet<>();

    private EmergencyTotemController() {}

    public static void tick(ServerPlayerEntity bot) {
        if (bot == null || !bot.isAlive()) return;
        UUID id = bot.getUuid();
        if (bot.getHealth() > 6.0f) POPPED.remove(id);

        if (bot.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING)) {
            if (bot.getHealth() > 6.0f && ARMED.remove(id)) {
                // The bot survived without popping and has recovered above the
                // emergency threshold; return to shield-based defense.
                equipOffhand(bot, Items.SHIELD);
                return;
            }
            ARMED.add(id);
            return;
        }

        if (ARMED.remove(id)) {
            POPPED.add(id);
            // Restore a shield immediately if one is available. Normal combat and
            // auto-eating continue on the regular AI tick after this handoff.
            equipOffhand(bot, Items.SHIELD);
            return;
        }

        if (POPPED.contains(id) || bot.getHealth() > 6.0f) return;
        if (findSlot(bot, Items.TOTEM_OF_UNDYING) >= 0) {
            equipOffhand(bot, Items.TOTEM_OF_UNDYING);
            if (bot.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING)) ARMED.add(id);
        }
    }

    public static boolean hasPopped(ServerPlayerEntity bot) {
        return bot != null && POPPED.contains(bot.getUuid());
    }

    private static int findSlot(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        var inventory = bot.getInventory();
        for (int slot = 0; slot < Math.min(40, inventory.size()); slot++) {
            if (inventory.getStack(slot).isOf(item)) return slot;
        }
        return -1;
    }

    private static boolean equipOffhand(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        if (bot.getOffHandStack().isOf(item)) return true;
        int slot = findSlot(bot, item);
        if (slot < 0) return false;
        var inventory = bot.getInventory();
        ItemStack candidate = inventory.getStack(slot).copy();
        ItemStack previous = bot.getOffHandStack().copy();
        inventory.setStack(slot, previous);
        bot.equipStack(EquipmentSlot.OFFHAND, candidate);
        return true;
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        ARMED.remove(bot.getUuid());
        POPPED.remove(bot.getUuid());
    }
}
