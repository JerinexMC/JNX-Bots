package com.jerinex.bot.bot;

import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Smart Mending for Hard, Smart and NN bots.
 *
 * Only one Mending armor piece is equipped while XP is being thrown. A bottle
 * is allocated to the piece with the lowest remaining durability, then the
 * controller re-evaluates the deficits so equal-durability pieces rotate
 * fairly instead of dumping every bottle into one slot.
 */
public final class SmartMendingController {
    private static final EquipmentSlot[] ARMOR_SLOTS = {
        EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    private static final class Session {
        final ItemStack[] armor = new ItemStack[4];
        ItemStack originalOffhand = ItemStack.EMPTY;
        ItemStack originalMainhand = ItemStack.EMPTY;
        int bottleSlot = -1;
        int mainhandStoredSlot = -1;
        int mainhandSwapSlot = -1;
        int originalSelectedSlot = -1;
        int activePiece = -1;
        int useAccumulator;
        long lastUseTick = -1;
        boolean prepared;
        boolean interrupted;
        int nextTieBreak;
        boolean rotatePiece = true;
    }

    private SmartMendingController() {}

    /** Returns true while mending or deliberately creating distance to begin it. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || !bot.isAlive() || !eligibleDifficulty(bot)) return false;
        RegistryEntry<Enchantment> mending = bot.getEntityWorld().getRegistryManager()
            .getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.MENDING);
        if (mending == null) return false;

        Session session = SESSIONS.get(bot.getUuid());
        boolean justCreated = session == null;
        int[] equipped = equippedMendingPieces(bot, mending);
        boolean hasBottle = session != null || findBottleSlot(bot) >= 0;
        boolean shouldStart = hasBottle && hasCriticalPiece(bot, equipped);

        if (session == null && !shouldStart) return false;
        if (session == null) {
            session = new Session();
            for (int i = 0; i < ARMOR_SLOTS.length; i++) {
                ItemStack worn = bot.getEquippedStack(ARMOR_SLOTS[i]);
                session.armor[i] = worn.isEmpty() ? ItemStack.EMPTY : worn.copy();
            }
            SESSIONS.put(bot.getUuid(), session);
        }

        double distance = target == null || !target.isAlive()
            ? Double.POSITIVE_INFINITY : Math.sqrt(bot.squaredDistanceTo(target));
        if (target != null && target.isAlive() && distance <= 4.0) {
            if (session.prepared) restore(bot, session);
            session.interrupted = true;
            session.activePiece = -1;
            session.rotatePiece = true;
            // Keep the session: the next safe gap can resume even above 60 durability.
            retreatOrPearl(bot, target, tick);
            return true;
        }

        if (session.interrupted && target != null && target.isAlive()
            && opponentHasLowerMendingArmor(target, lowestRemaining(session.armor))) {
            restore(bot, session);
            SESSIONS.remove(bot.getUuid());
            return false;
        }

        if (target != null && target.isAlive() && distance < 4.0
            && (justCreated || session.interrupted)) {
            retreatOrPearl(bot, target, tick);
            return true;
        }
        if (!session.prepared) {
            if (!prepare(bot, session)) {
                restore(bot, session);
                SESSIONS.remove(bot.getUuid());
                return false;
            }
        }

        int next = session.activePiece >= 0 && !session.rotatePiece
            ? session.activePiece : chooseLowestPiece(bot, session, mending);
        if (next < 0) {
            restore(bot, session);
            SESSIONS.remove(bot.getUuid());
            return false;
        }
        equipOnly(bot, session, next);
        session.rotatePiece = false;
        faceAndMove(bot, target);
        session.useAccumulator += 13;
        if (session.useAccumulator >= 20 && tick != session.lastUseTick) {
            session.useAccumulator -= 20;
            session.lastUseTick = tick;
            if (bot.getOffHandStack().isOf(Items.EXPERIENCE_BOTTLE)) {
                var result = bot.interactionManager.interactItem(
                    bot, bot.getEntityWorld(), bot.getOffHandStack(), Hand.OFF_HAND);
                if (result.isAccepted()) session.rotatePiece = true;
                else session.useAccumulator = Math.min(session.useAccumulator, 19);
            }
        }
        // Refill from another inventory stack before ending the repair session.
        if (!bot.getOffHandStack().isOf(Items.EXPERIENCE_BOTTLE) || bot.getOffHandStack().isEmpty()) {
            int nextBottleSlot = findBottleSlot(bot, session.bottleSlot);
            if (nextBottleSlot >= 0 && nextBottleSlot != bot.getInventory().getSelectedSlot()) {
                ItemStack nextBottles = bot.getInventory().getStack(nextBottleSlot).copy();
                bot.getInventory().setStack(nextBottleSlot, ItemStack.EMPTY);
                if (session.bottleSlot >= 0 && session.bottleSlot < bot.getInventory().size()) {
                    bot.getInventory().setStack(session.bottleSlot, ItemStack.EMPTY);
                }
                session.bottleSlot = nextBottleSlot;
                bot.equipStack(EquipmentSlot.OFFHAND, nextBottles);
            } else {
                restore(bot, session);
                SESSIONS.remove(bot.getUuid());
            }
        }
        return true;
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        Session session = SESSIONS.remove(bot.getUuid());
        if (session != null) restore(bot, session);
    }

    private static boolean eligibleDifficulty(ServerPlayerEntity bot) {
        String difficulty = BotManager.difficulty(bot.getName().getString());
        return difficulty.equals("hard") || difficulty.equals("smart") || difficulty.equals("nn");
    }

    private static int[] equippedMendingPieces(ServerPlayerEntity bot, RegistryEntry<Enchantment> mending) {
        int[] result = new int[4];
        for (int i = 0; i < 4; i++) {
            ItemStack stack = bot.getEquippedStack(ARMOR_SLOTS[i]);
            result[i] = !stack.isEmpty() && stack.isDamageable()
                && EnchantmentHelper.getLevel(mending, stack) > 0 ? stack.getMaxDamage() - stack.getDamage() : -1;
        }
        return result;
    }

    private static boolean hasCriticalPiece(ServerPlayerEntity bot, int[] remaining) {
        for (int value : remaining) if (value >= 0 && value <= 60) return true;
        return false;
    }

    private static boolean prepare(ServerPlayerEntity bot, Session session) {
        int bottle = findBottleSlot(bot);
        if (bottle < 0) return false;
        session.mainhandStoredSlot = -1;
        session.mainhandSwapSlot = -1;
        session.originalSelectedSlot = bot.getInventory().getSelectedSlot();
        session.originalOffhand = bot.getOffHandStack().copy();
        session.originalMainhand = bot.getMainHandStack().copy();
        session.bottleSlot = bottle;
        ItemStack bottleStack = bot.getInventory().getStack(bottle).copy();

        if (bottle == session.originalSelectedSlot) {
            int storage = findEmptyInventorySlot(bot, bottle);
            if (storage < 0) return false;
            session.mainhandStoredSlot = storage;
            bot.getInventory().setStack(storage, session.originalMainhand.copy());
            bot.getInventory().setStack(bottle, session.originalOffhand.copy());
            bot.equipStack(EquipmentSlot.OFFHAND, bottleStack);
            session.prepared = true;
            bot.getInventory().setSelectedSlot(storage);
        } else {
            bot.getInventory().setStack(bottle, session.originalOffhand.copy());
            bot.equipStack(EquipmentSlot.OFFHAND, bottleStack);
            session.prepared = true;
        }

        if (hasMending(bot, bot.getMainHandStack())) {
            int safe = findNonMendingSlot(bot, session);
            if (safe < 0) return false;
            bot.getInventory().setSelectedSlot(safe);
        }
        session.interrupted = false;
        session.activePiece = -1;
        session.rotatePiece = true;
        return true;
    }

    private static int findBottleSlot(ServerPlayerEntity bot) {
        return findBottleSlot(bot, -1);
    }

    private static int findBottleSlot(ServerPlayerEntity bot, int excludedSlot) {
        int selected = bot.getInventory().getSelectedSlot();
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            if (i != selected && i != excludedSlot
                && bot.getInventory().getStack(i).isOf(Items.EXPERIENCE_BOTTLE)) return i;
        }
        if (selected >= 0 && selected < Math.min(36, bot.getInventory().size())
            && selected != excludedSlot
            && bot.getInventory().getStack(selected).isOf(Items.EXPERIENCE_BOTTLE)) return selected;
        return -1;
    }

    private static int findEmptyInventorySlot(ServerPlayerEntity bot, int excluded) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            if (i != excluded && bot.getInventory().getStack(i).isEmpty()) return i;
        }
        return -1;
    }

    private static int findNonMendingSlot(ServerPlayerEntity bot, Session session) {
        RegistryEntry<Enchantment> mending = bot.getEntityWorld().getRegistryManager()
            .getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.MENDING);
        if (mending == null) return -1;
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (i == bot.getInventory().getSelectedSlot()
                || stack.isEmpty() || EnchantmentHelper.getLevel(mending, stack) > 0) continue;
            if (i >= 9) {
                bot.getInventory().swapSlotWithHotbar(i);
                session.mainhandSwapSlot = i;
                return bot.getInventory().getSelectedSlot();
            }
            return i;
        }
        return -1;
    }

    private static boolean hasMending(ServerPlayerEntity bot, ItemStack stack) {
        RegistryEntry<Enchantment> mending = bot.getEntityWorld().getRegistryManager()
            .getOrThrow(RegistryKeys.ENCHANTMENT).getOrThrow(Enchantments.MENDING);
        return mending != null && EnchantmentHelper.getLevel(mending, stack) > 0;
    }

    private static void equipOnly(ServerPlayerEntity bot, Session session, int selected) {
        if (session.activePiece == selected) return;
        if (session.activePiece >= 0) {
            EquipmentSlot oldSlot = ARMOR_SLOTS[session.activePiece];
            session.armor[session.activePiece] = bot.getEquippedStack(oldSlot).copy();
            bot.equipStack(oldSlot, ItemStack.EMPTY);
        }
        // Capture the currently worn copy before the initial strip, then equip exactly one piece.
        for (int i = 0; i < 4; i++) {
            if (i == selected) continue;
            ItemStack worn = bot.getEquippedStack(ARMOR_SLOTS[i]);
            if (!worn.isEmpty()) {
                session.armor[i] = worn.copy();
                bot.equipStack(ARMOR_SLOTS[i], ItemStack.EMPTY);
            }
        }
        ItemStack piece = session.armor[selected];
        if (piece == null || piece.isEmpty()) {
            session.activePiece = -1;
            return;
        }
        bot.equipStack(ARMOR_SLOTS[selected], piece);
        session.activePiece = selected;
    }

    private static int chooseLowestPiece(ServerPlayerEntity bot, Session session,
            RegistryEntry<Enchantment> mending) {
        if (session.activePiece >= 0) {
            session.armor[session.activePiece] = bot.getEquippedStack(ARMOR_SLOTS[session.activePiece]).copy();
        }
        int selected = -1, lowest = Integer.MAX_VALUE;
        int start = session.activePiece >= 0 ? (session.activePiece + 1) % 4 : session.nextTieBreak;
        for (int offset = 0; offset < 4; offset++) {
            int i = (start + offset) % 4;
            ItemStack stack = session.armor[i];
            if (stack == null || stack.isEmpty() || !stack.isDamageable()
                || EnchantmentHelper.getLevel(mending, stack) == 0) continue;
            int remaining = stack.getMaxDamage() - stack.getDamage();
            if (remaining > 0 && remaining < lowest) {
                lowest = remaining;
                selected = i;
            }
        }
        if (selected >= 0) session.nextTieBreak = (selected + 1) % 4;
        return selected;
    }

    private static int lowestRemaining(ItemStack[] armor) {
        int lowest = Integer.MAX_VALUE;
        for (ItemStack stack : armor) if (stack != null && !stack.isEmpty() && stack.isDamageable()) {
            lowest = Math.min(lowest, stack.getMaxDamage() - stack.getDamage());
        }
        return lowest == Integer.MAX_VALUE ? -1 : lowest;
    }

    private static boolean opponentHasLowerMendingArmor(LivingEntity target, int botLowest) {
        if (botLowest < 0) return false;
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            ItemStack stack = target.getEquippedStack(slot);
            if (!stack.isEmpty() && stack.isDamageable() && stack.getMaxDamage() - stack.getDamage() < botLowest) return true;
        }
        return false;
    }

    private static void retreatOrPearl(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (PearlPvpController.throwMendingEscapePearl(bot, target, tick)) {
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            return;
        }
        Vec3d away = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
        if (away.lengthSquared() < 0.001) away = new Vec3d(-Math.sin(Math.toRadians(bot.getYaw())),
            0.0, Math.cos(Math.toRadians(bot.getYaw())));
        away = away.normalize();
        float yaw = (float)(MathHelper.atan2(away.z, away.x) * 180.0 / Math.PI) - 90.0f;
        bot.setYaw(yaw);
        bot.setHeadYaw(yaw);
        bot.setPitch(8.0f);
        bot.forwardSpeed = 1.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(true);
        bot.setVelocity(away.x * 0.28, bot.getVelocity().y, away.z * 0.28);
    }

    private static void faceAndMove(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d direction;
        if (target != null && target.isAlive()) {
            direction = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
            if (direction.lengthSquared() < 0.001) direction = new Vec3d(-Math.sin(Math.toRadians(bot.getYaw())),
                0.0, Math.cos(Math.toRadians(bot.getYaw())));
        } else {
            direction = new Vec3d(-Math.sin(Math.toRadians(bot.getYaw())), 0.0,
                Math.cos(Math.toRadians(bot.getYaw())));
        }
        direction = direction.normalize();
        float yaw = (float)(MathHelper.atan2(direction.z, direction.x) * 180.0 / Math.PI) - 90.0f;
        bot.setYaw(yaw);
        bot.setHeadYaw(yaw);
        bot.setPitch(12.0f);
        bot.forwardSpeed = 1.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(true);
        bot.setVelocity(direction.x * 0.22, bot.getVelocity().y, direction.z * 0.22);
    }

    private static void restore(ServerPlayerEntity bot, Session session) {
        if (session.activePiece >= 0) {
            session.armor[session.activePiece] = bot.getEquippedStack(ARMOR_SLOTS[session.activePiece]).copy();
        }
        for (int i = 0; i < 4; i++) {
            ItemStack worn = bot.getEquippedStack(ARMOR_SLOTS[i]);
            if (!worn.isEmpty()) bot.equipStack(ARMOR_SLOTS[i], ItemStack.EMPTY);
            ItemStack saved = session.armor[i];
            if (saved != null && !saved.isEmpty()) bot.equipStack(ARMOR_SLOTS[i], saved.copy());
        }
        if (session.prepared) {
            if (session.mainhandSwapSlot >= 9) bot.getInventory().swapSlotWithHotbar(session.mainhandSwapSlot);
            ItemStack bottles = bot.getOffHandStack().copy();
            bot.equipStack(EquipmentSlot.OFFHAND, session.originalOffhand.copy());
            if (session.bottleSlot >= 0 && session.bottleSlot < bot.getInventory().size()) {
                bot.getInventory().setStack(session.bottleSlot, bottles);
            }
            if (session.mainhandStoredSlot >= 0 && session.originalSelectedSlot >= 0) {
                // The selected slot originally held the sword/tool. Put that exact
                // stack back instead of leaving it in an arbitrary empty storage slot.
                ItemStack storedMainhand = bot.getInventory().getStack(session.mainhandStoredSlot).copy();
                if (!storedMainhand.isEmpty()) {
                    bot.getInventory().setStack(session.originalSelectedSlot, storedMainhand);
                    bot.getInventory().setStack(session.mainhandStoredSlot, ItemStack.EMPTY);
                }
                bot.getInventory().setSelectedSlot(session.originalSelectedSlot);
            } else if (session.originalSelectedSlot >= 0) {
                bot.getInventory().setSelectedSlot(session.originalSelectedSlot);
            }
            bot.getInventory().markDirty();
            bot.playerScreenHandler.sendContentUpdates();
        }
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        bot.setSprinting(false);
        session.prepared = false;
    }
}
