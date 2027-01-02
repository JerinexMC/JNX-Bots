package com.jerinex.bot.bot;

import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Smart Mending is deliberately limited to Hard, Smart and NN bots.
 * Armor is only temporarily moved into free inventory slots; every pause/end
 * path restores the original equipment before combat gets control again.
 */
public final class SmartMendingController {
    private static final Map<UUID, Session> SESSIONS = new HashMap<>();
    private static final EquipmentSlot[] ARMOR = {
        EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    private static final class Session {
        final ItemStack[] originalArmor = new ItemStack[4];
        final int[] storedSlots = {-1, -1, -1, -1};
        ItemStack originalOffhand = ItemStack.EMPTY;
        ItemStack originalMainhand = ItemStack.EMPTY;
        int offhandBottleSlot = -1;
        int mainhandStorageSlot = -1;
        int useAccumulator;
        int burstUses;
        long nextBurstTick;
        boolean prepared;
        Session(ServerPlayerEntity bot) {
            for (int i = 0; i < ARMOR.length; i++) originalArmor[i] = bot.getEquippedStack(ARMOR[i]).copy();
            originalOffhand = bot.getOffHandStack().copy();
            originalMainhand = bot.getMainHandStack().copy();
        }
    }

    private SmartMendingController() {}

    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || !bot.isAlive() || !allowed(bot)) return false;
        UUID id = bot.getUuid();
        Session session = SESSIONS.get(id);
        if (session == null) {
            if (!hasCriticalMendingArmor(bot)) return false;
            if (target != null && target.isAlive() && target.squaredDistanceTo(bot) < 16.0
                && isArmed(target)) return false;
            session = new Session(bot);
            if (!prepare(bot, session)) return false;
            SESSIONS.put(id, session);
        }

        // Pause mending only for an armed opponent inside four blocks. Keep the
        // session so it resumes automatically once distance/weapon condition clears.
        if (target != null && target.isAlive() && target.squaredDistanceTo(bot) < 16.0 && isArmed(target)) {
            restore(bot, session);
            SESSIONS.remove(id);
            return false;
        }

        if (!session.prepared && !prepare(bot, session)) {
            restore(bot, session);
            SESSIONS.remove(id);
            return false;
        }
        session.prepared = true;

        if (bot.getOffHandStack().isEmpty() || !bot.getOffHandStack().isOf(Items.EXPERIENCE_BOTTLE)) {
            restore(bot, session);
            SESSIONS.remove(id);
            return false;
        }

        focusLowestDurabilityArmor(bot, session);
        moveAndAim(bot, target);

        // 14 offhand uses per second: 14/20 of a use per server tick.
        session.useAccumulator += 14;
        if (session.useAccumulator >= 20) {
            session.useAccumulator -= 20;
            if (tick >= session.nextBurstTick && bot.getOffHandStack().isOf(Items.EXPERIENCE_BOTTLE)) {
                bot.interactionManager.interactItem(bot, bot.getEntityWorld(), bot.getOffHandStack(), Hand.OFF_HAND);
                session.burstUses++;
                if (session.burstUses >= 4) {
                    session.burstUses = 0;
                    session.nextBurstTick = tick + 2;
                }
            }
        }

        if (tick % 2L == 0L) pullNearbyExperienceOrbs(bot);
        if (allMendingArmorAtTarget(bot, session)) {
            restore(bot, session);
            SESSIONS.remove(id);
            return false;
        }
        return true;
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        Session session = SESSIONS.remove(bot.getUuid());
        if (session != null) restore(bot, session);
    }

    private static boolean allowed(ServerPlayerEntity bot) {
        String difficulty = BotManager.difficulty(bot.getName().getString());
        return "hard".equals(difficulty) || "smart".equals(difficulty) || "nn".equals(difficulty);
    }

    private static boolean hasCriticalMendingArmor(ServerPlayerEntity bot) {
        for (EquipmentSlot slot : ARMOR) {
            ItemStack stack = bot.getEquippedStack(slot);
            if (isMending(bot, stack) && stack.getMaxDamage() > 0
                && stack.getMaxDamage() - stack.getDamage() <= 50 && stack.getDamage() > 0) return true;
        }
        return false;
    }

    private static boolean hasAnyDamagedMendingArmor(ServerPlayerEntity bot) {
        for (EquipmentSlot slot : ARMOR) {
            ItemStack stack = bot.getEquippedStack(slot);
            if (isMending(bot, stack) && stack.getMaxDamage() > 0 && stack.getDamage() > 0) return true;
        }
        return false;
    }

    private static boolean isMending(ServerPlayerEntity bot, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        ServerWorld world = (ServerWorld) bot.getEntityWorld();
        var mending = world.getRegistryManager().getOrThrow(RegistryKeys.ENCHANTMENT)
            .getEntry(Enchantments.MENDING.getValue()).orElse(null);
        return mending != null && EnchantmentHelper.getLevel(mending, stack) > 0;
    }

    private static boolean isArmed(LivingEntity entity) {
        return isWeapon(entity.getMainHandStack()) || isWeapon(entity.getOffHandStack());
    }

    private static boolean isWeapon(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        String path = net.minecraft.registry.Registries.ITEM.getId(stack.getItem()).getPath();
        return path.endsWith("_sword") || path.endsWith("_axe") || path.equals("mace")
            || path.equals("trident") || path.equals("bow") || path.equals("crossbow");
    }

    private static boolean prepare(ServerPlayerEntity bot, Session session) {
        var inventory = bot.getInventory();
        // XP bottles may already be in the offhand. In that case, keep using
        // that stack directly instead of requiring a second stack in inventory.
        boolean bottlesAlreadyOffhand = session.originalOffhand.isOf(Items.EXPERIENCE_BOTTLE);
        int needed = bottlesAlreadyOffhand ? 0 : 1;
        for (ItemStack stack : session.originalArmor) if (!stack.isEmpty()) needed++;
        if (isMending(bot, session.originalMainhand)) needed++;
        int empty = 0;
        for (int i = 0; i < 36; i++) if (inventory.getStack(i).isEmpty()) empty++;
        if (empty < needed) return false;

        // Reserve storage slots before moving anything, so no item can be dropped.
        for (int i = 0; i < session.originalArmor.length; i++) {
            if (session.originalArmor[i].isEmpty()) continue;
            int slot = findEmpty(inventory);
            if (slot < 0) return false;
            session.storedSlots[i] = slot;
            inventory.setStack(slot, session.originalArmor[i].copy());
            bot.equipStack(ARMOR[i], ItemStack.EMPTY);
        }

        if (isMending(bot, session.originalMainhand)) {
            session.mainhandStorageSlot = findEmpty(inventory);
            if (session.mainhandStorageSlot < 0) { restore(bot, session); return false; }
            inventory.setStack(session.mainhandStorageSlot, session.originalMainhand.copy());
            bot.equipStack(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        }

        if (!bottlesAlreadyOffhand) {
            int bottleSlot = -1;
            for (int i = 0; i < 36; i++) {
                if (inventory.getStack(i).isOf(Items.EXPERIENCE_BOTTLE)) { bottleSlot = i; break; }
            }
            if (bottleSlot < 0) { restore(bot, session); return false; }
            session.offhandBottleSlot = bottleSlot;
            ItemStack bottles = inventory.getStack(bottleSlot).copy();
            inventory.setStack(bottleSlot, session.originalOffhand.copy());
            bot.equipStack(EquipmentSlot.OFFHAND, bottles);
        }
        inventory.markDirty();
        bot.playerScreenHandler.sendContentUpdates();
        session.prepared = true;
        return true;
    }

    private static int findEmpty(net.minecraft.entity.player.PlayerInventory inventory) {
        for (int i = 0; i < 36; i++) if (inventory.getStack(i).isEmpty()) return i;
        return -1;
    }

    private static int repairTarget(ServerPlayerEntity bot, Session session) {
        int smallestMax = Integer.MAX_VALUE;
        for (ItemStack stack : session.originalArmor) {
            if (!stack.isEmpty() && stack.getMaxDamage() > 0 && isMending(bot, stack)) smallestMax = Math.min(smallestMax, stack.getMaxDamage());
        }
        return smallestMax == Integer.MAX_VALUE ? 0 : Math.min(300, smallestMax);
    }

    private static boolean allMendingArmorAtTarget(ServerPlayerEntity bot, Session session) {
        int target = repairTarget(bot, session);
        if (target <= 0) return true;
        for (int i = 0; i < ARMOR.length; i++) {
            ItemStack stored = session.storedSlots[i] >= 0 ? bot.getInventory().getStack(session.storedSlots[i]) : ItemStack.EMPTY;
            ItemStack stack = stored.isEmpty() ? bot.getEquippedStack(ARMOR[i]) : stored;
            if (!stack.isEmpty() && isMending(bot, stack) && stack.getMaxDamage() - stack.getDamage() < target) return false;
        }
        return true;
    }

    private static void focusLowestDurabilityArmor(ServerPlayerEntity bot, Session session) {
        for (int i = 0; i < ARMOR.length; i++) {
            ItemStack worn = bot.getEquippedStack(ARMOR[i]);
            if (!worn.isEmpty() && isMending(bot, worn) && session.storedSlots[i] >= 0) {
                bot.getInventory().setStack(session.storedSlots[i], worn.copy());
                bot.equipStack(ARMOR[i], ItemStack.EMPTY);
            }
        }
        double min = Double.MAX_VALUE;
        for (int i = 0; i < ARMOR.length; i++) {
            int slot = session.storedSlots[i]; if (slot < 0) continue;
            ItemStack stack = bot.getInventory().getStack(slot);
            if (!stack.isEmpty() && isMending(bot, stack) && stack.getDamage() > 0) min = Math.min(min, (double)(stack.getMaxDamage() - stack.getDamage()) / stack.getMaxDamage());
        }
        if (min == Double.MAX_VALUE) return;
        for (int i = 0; i < ARMOR.length; i++) {
            int slot = session.storedSlots[i]; if (slot < 0) continue;
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty() || !isMending(bot, stack) || stack.getDamage() <= 0) continue;
            double ratio = (double)(stack.getMaxDamage() - stack.getDamage()) / stack.getMaxDamage();
            if (ratio <= min + 0.05) { bot.equipStack(ARMOR[i], stack.copy()); bot.getInventory().setStack(slot, ItemStack.EMPTY);  }
        }
        bot.playerScreenHandler.sendContentUpdates();
    }

    private static void pullNearbyExperienceOrbs(ServerPlayerEntity bot) {
        var box = bot.getBoundingBox().expand(4.0);
        for (ExperienceOrbEntity orb : bot.getEntityWorld().getEntitiesByClass(ExperienceOrbEntity.class, box, ExperienceOrbEntity::isAlive)) {
            orb.setPosition(bot.getX(), bot.getY() + 0.35, bot.getZ());
            orb.setVelocity(Vec3d.ZERO);
        }
    }

    private static void moveAndAim(ServerPlayerEntity bot, LivingEntity target) {
        if (target != null && target.isAlive()) {
            Vec3d away = bot.getEntityPos().subtract(target.getEntityPos()).normalize();
            Vec3d side = new Vec3d(-away.z, 0, away.x).multiply((bot.getUuid().hashCode() & 1) == 0 ? 0.55 : -0.55);
            Vec3d motion = away.multiply(0.20).add(side).normalize().multiply(0.22);
            bot.setVelocity(motion.x, bot.getVelocity().y, motion.z);
            bot.setSprinting(true);

            // Aim forward with a strong downward angle while mending.
            bot.setPitch(55.0f);
        } else {
            bot.setSprinting(true);
            bot.setPitch(55.0f);
        }
        bot.setJumping(false);
    }

    private static void restore(ServerPlayerEntity bot, Session session) {
        var inventory = bot.getInventory();
        for (int i = 0; i < ARMOR.length; i++) {
            int slot = session.storedSlots[i];
            if (slot >= 0) {
                ItemStack stored = inventory.getStack(slot);
                if (!stored.isEmpty()) {
                    bot.equipStack(ARMOR[i], stored.copy());
                    inventory.setStack(slot, ItemStack.EMPTY);
                }
            } else if (!session.originalArmor[i].isEmpty() && bot.getEquippedStack(ARMOR[i]).isEmpty()) {
                bot.equipStack(ARMOR[i], session.originalArmor[i].copy());
            }
        }
        if (!session.originalMainhand.isEmpty() && session.mainhandStorageSlot >= 0) {
            bot.equipStack(EquipmentSlot.MAINHAND, session.originalMainhand.copy());
            inventory.setStack(session.mainhandStorageSlot, ItemStack.EMPTY);
        }
        if (session.offhandBottleSlot >= 0) {
            ItemStack bottles = bot.getOffHandStack().copy();
            bot.equipStack(EquipmentSlot.OFFHAND, session.originalOffhand.copy());
            inventory.setStack(session.offhandBottleSlot, bottles);
        }
        inventory.markDirty();
        bot.playerScreenHandler.sendContentUpdates();
    }
}
