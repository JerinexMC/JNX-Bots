package com.jerinex.bot.bot;

import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/** Sword-kit eating behavior. Vanilla item-use ticking handles food consumption. */
public final class SwordHealingController {
    private static final Map<String, EatState> STATES = new HashMap<>();
    private static final Random RANDOM = new Random();

    private static final class EatState {
        boolean eating;
        boolean gambling;
        boolean gambleDecisionMade;
        boolean opponentWasEating;
        float lastBotHealth = 20.0f;
        float lastTargetHealth = 20.0f;
        int foodSlot = -1;
        long lastDamageTick;
        long nextHealTick;
    }

    private SwordHealingController() {}

    public static boolean isEating(String botName) {
        EatState state = STATES.get(botName.toLowerCase(java.util.Locale.ROOT));
        return state != null && state.eating;
    }

    public static void ensureShield(ServerPlayerEntity bot) {
        ensureShieldOffhand(bot);
    }

    public static boolean hasFood(ServerPlayerEntity bot) {
        for (int slot = 0; slot < 36; slot++) {
            if (isFood(bot.getInventory().getStack(slot))) return true;
        }
        return isFood(bot.getOffHandStack());
    }

    public static boolean isFood(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        String id = Registries.ITEM.getId(stack.getItem()).getPath();
        return id.equals("golden_apple") || id.equals("enchanted_golden_apple")
            || id.equals("cooked_beef") || id.equals("cooked_porkchop")
            || id.equals("cooked_mutton") || id.equals("cooked_chicken")
            || id.equals("cooked_rabbit") || id.equals("bread")
            || id.equals("baked_potato") || id.equals("golden_carrot")
            || id.equals("apple") || id.equals("carrot") || id.equals("potato")
            || id.equals("beetroot") || id.equals("dried_kelp")
            || id.equals("pumpkin_pie") || id.equals("cookie")
            || id.equals("melon_slice") || id.equals("sweet_berries")
            || id.equals("glow_berries") || id.equals("chorus_fruit")
            || id.equals("honey_bottle") || id.equals("cooked_cod")
            || id.equals("cooked_salmon") || id.equals("tropical_fish")
            || id.equals("pufferfish") || id.equals("rotten_flesh")
            || id.equals("spider_eye") || id.equals("poisonous_potato")
            || id.equals("raw_beef") || id.equals("raw_porkchop")
            || id.equals("raw_mutton") || id.equals("raw_chicken")
            || id.equals("raw_rabbit") || id.equals("raw_cod")
            || id.equals("raw_salmon");
    }

    /** Returns true while eating or while a post-gamble counter-eat is performed. */
    public static boolean tick(ServerPlayerEntity bot, PlayerEntity target, double distance, long tick) {
        String key = bot.getName().getString().toLowerCase(java.util.Locale.ROOT);
        EatState state = STATES.computeIfAbsent(key, ignored -> new EatState());

        float health = bot.getHealth();
        float targetHealth = target.getHealth();
        if (health < state.lastBotHealth - 0.01f) state.lastDamageTick = tick;

        if (state.eating) {
            if (bot.isUsingItem()) {
                retreatWhileEating(bot, target);
                state.lastBotHealth = health;
                state.lastTargetHealth = targetHealth;
                return true;
            }
            state.eating = false;
            state.nextHealTick = tick + 40;
            equipSword(bot);
            state.foodSlot = -1;
        }

        // Gambling is only considered when BOTH fighters are at four hearts or less.
        // Roll once on entering that danger window; never mirror ordinary opponent eating.
        if (!state.gambleDecisionMade && health <= 8.0f && targetHealth <= 8.0f) {
            state.gambling = RANDOM.nextFloat() < 0.75f;
            state.gambleDecisionMade = true;
        }
        if (health > 8.0f || targetHealth > 8.0f) {
            state.gambling = false;
            state.gambleDecisionMade = false;
        }

        boolean opponentEating = target.isUsingItem();
        boolean opponentJustFinished = state.opponentWasEating && !opponentEating;
        state.opponentWasEating = opponentEating;

        if (opponentJustFinished && state.gambling && distance <= 3.0 && hasFood(bot)) {
            equipSword(bot);
            bot.setSprinting(true);
            bot.attack(target);
            bot.swingHand(Hand.MAIN_HAND);
            if (bot.isOnGround()) bot.jump();
            if (startEating(bot, state)) {
                retreatWhileEating(bot, target);
                state.lastBotHealth = health;
                state.lastTargetHealth = targetHealth;
                return true;
            }
        }

        // Predict imminent danger from the opponent's actual attack attribute and
        // the bot's armor. Start healing when roughly two strong hits could finish it.
        double incomingCritDamage = estimateIncomingCritDamage(target, bot);
        boolean dangerHeal = health <= incomingCritDamage * 2.0;
        boolean universalHeal = dangerHeal;

        if (state.gambling && opponentEating && distance <= 5.0) {
            double swordDamage = estimateSwordDamage(bot, target);
            double approachTicks = Math.max(0.0, distance - 2.8) / 0.28;
            boolean canReachBeforeFoodFinishes = approachTicks <= 32.0;
            boolean canFinishOpponent = targetHealth <= swordDamage;
            universalHeal = !(canReachBeforeFoodFinishes && canFinishOpponent);
        }
        // At safe distance, still heal when the incoming-damage estimate says the
        // next two strong hits are lethal; do not eat merely because health is not full.
        boolean shouldEat = tick >= state.nextHealTick && hasFood(bot)
            && universalHeal && distance > 2.7;
        if (shouldEat && startEating(bot, state)) {
            retreatWhileEating(bot, target);
            state.lastBotHealth = health;
            state.lastTargetHealth = targetHealth;
            return true;
        }

        state.lastBotHealth = health;
        state.lastTargetHealth = targetHealth;
        return false;
    }

    private static boolean startEating(ServerPlayerEntity bot, EatState state) {
        ensureShieldOffhand(bot);
        int foodSlot = bestFoodSlot(bot);
        if (foodSlot < 0 && isFood(bot.getOffHandStack())) {
            int selected = bot.getInventory().getSelectedSlot();
            ItemStack mainHand = bot.getInventory().getStack(selected).copy();
            ItemStack offhand = bot.getOffHandStack().copy();
            bot.getInventory().setStack(selected, offhand);
            bot.equipStack(EquipmentSlot.OFFHAND, mainHand);
            foodSlot = selected;
        }
        if (foodSlot < 0) return false;
        String foodId = Registries.ITEM.getId(bot.getInventory().getStack(foodSlot).getItem()).getPath();
        if (!foodId.equals("golden_apple") && !foodId.equals("enchanted_golden_apple")
            && bot.getHungerManager().getFoodLevel() >= 20) return false;
        ensureShieldOffhand(bot);
        state.foodSlot = foodSlot;
        bot.getInventory().setSelectedSlot(foodSlot);
        bot.setCurrentHand(Hand.MAIN_HAND);
        state.eating = true;
        return true;
    }

    private static int bestFoodSlot(ServerPlayerEntity bot) {
        int golden = -1, steak = -1, other = -1;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (!isFood(stack)) continue;
            String id = Registries.ITEM.getId(stack.getItem()).getPath();
            if (id.equals("golden_apple") || id.equals("enchanted_golden_apple")) {
                golden = slot;
                break;
            }
            if (id.equals("cooked_beef")) steak = slot;
            else if (other < 0) other = slot;
        }
        int found = golden >= 0 ? golden : steak >= 0 ? steak : other;
        if (found >= 9) {
            int selected = bot.getInventory().getSelectedSlot();
            ItemStack held = bot.getInventory().getStack(selected).copy();
            ItemStack food = bot.getInventory().getStack(found).copy();
            bot.getInventory().setStack(selected, food);
            bot.getInventory().setStack(found, held);
            return selected;
        }
        return found;
    }

    private static void ensureShieldOffhand(ServerPlayerEntity bot) {
        if (Registries.ITEM.getId(bot.getOffHandStack().getItem()).getPath().equals("shield")) return;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (Registries.ITEM.getId(stack.getItem()).getPath().equals("shield")) {
                ItemStack oldOffhand = bot.getOffHandStack().copy();
                bot.equipStack(EquipmentSlot.OFFHAND, stack.copy());
                bot.getInventory().setStack(slot, oldOffhand);
                return;
            }
        }
    }

    private static void retreatWhileEating(ServerPlayerEntity bot, PlayerEntity target) {
        Vec3d away = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
        if (away.lengthSquared() > 0.0001) {
            // 0.04 blocks/tick is approximately 0.8 blocks/second, close to
            // vanilla's 20% food-use movement scale. Do not force sprint/jump:
            // that bypasses the food-use slowdown and caused the excessive speed.
            away = away.normalize().multiply(0.04);
            bot.setVelocity(away.x, bot.getVelocity().y, away.z);
        }
        bot.setSprinting(false);
    }

    private static void equipSword(ServerPlayerEntity bot) {
        String offhandId = Registries.ITEM.getId(bot.getOffHandStack().getItem()).getPath();
        if (offhandId.endsWith("_sword")) {
            int selected = bot.getInventory().getSelectedSlot();
            ItemStack held = bot.getInventory().getStack(selected).copy();
            ItemStack sword = bot.getOffHandStack().copy();
            bot.getInventory().setStack(selected, sword);
            bot.equipStack(EquipmentSlot.OFFHAND, held);
        }
        int bestSlot = -1, bestScore = -1;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = bot.getInventory().getStack(slot);
            if (stack.isEmpty()) continue;
            String id = Registries.ITEM.getId(stack.getItem()).getPath();
            if (!id.endsWith("_sword")) continue;
            int material = id.startsWith("netherite_") ? 6 : id.startsWith("diamond_") ? 5
                : id.startsWith("iron_") ? 4 : id.startsWith("stone_") ? 3
                : id.startsWith("golden_") ? 2 : id.startsWith("wooden_") ? 1 : 0;
            int score = material * 1000 + (stack.isDamageable() ? stack.getMaxDamage() - stack.getDamage() : 0);
            if (score > bestScore) { bestScore = score; bestSlot = slot; }
        }
        if (bestSlot >= 9) {
            int selected = bot.getInventory().getSelectedSlot();
            ItemStack held = bot.getInventory().getStack(selected).copy();
            ItemStack sword = bot.getInventory().getStack(bestSlot).copy();
            bot.getInventory().setStack(selected, sword);
            bot.getInventory().setStack(bestSlot, held);
            bestSlot = selected;
        }
        if (bestSlot >= 0) bot.getInventory().setSelectedSlot(bestSlot);
    }

    private static double estimateIncomingCritDamage(PlayerEntity attacker, ServerPlayerEntity defender) {
        double rawDamage = attacker.getAttributeValue(net.minecraft.entity.attribute.EntityAttributes.ATTACK_DAMAGE);
        if (rawDamage <= 0.0) rawDamage = 1.0;
        double armor = defender.getAttributeValue(net.minecraft.entity.attribute.EntityAttributes.ARMOR);
        double toughness = defender.getAttributeValue(net.minecraft.entity.attribute.EntityAttributes.ARMOR_TOUGHNESS);
        double effectiveArmor = Math.min(20.0,
            Math.max(armor / 5.0, armor - rawDamage / (2.0 + toughness / 4.0)));
        double normalDamage = rawDamage * (1.0 - effectiveArmor / 25.0);
        return Math.max(1.0, normalDamage * 1.5);
    }

    private static double estimateSwordDamage(ServerPlayerEntity bot, PlayerEntity target) {
        double rawDamage = bot.getAttributeValue(net.minecraft.entity.attribute.EntityAttributes.ATTACK_DAMAGE);
        if (rawDamage <= 0.0) {
            String id = Registries.ITEM.getId(bot.getMainHandStack().getItem()).getPath();
            rawDamage = id.startsWith("netherite_") ? 8.0 : id.startsWith("diamond_") ? 7.0
                : id.startsWith("iron_") ? 6.0 : id.startsWith("stone_") ? 5.0 : 4.0;
        }
        double armor = target.getAttributeValue(net.minecraft.entity.attribute.EntityAttributes.ARMOR);
        double toughness = target.getAttributeValue(net.minecraft.entity.attribute.EntityAttributes.ARMOR_TOUGHNESS);
        double effectiveArmor = Math.min(20.0, Math.max(armor / 5.0, armor - rawDamage / (2.0 + toughness / 4.0)));
        return rawDamage * (1.0 - effectiveArmor / 25.0);
    }

    public static void clear(String botName) {
        STATES.remove(botName.toLowerCase(java.util.Locale.ROOT));
    }
}
