package com.jerinex.bot.bot;

import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;

/**
 * Keeps consumable/combat supplies available in the hotbar without discarding
 * the remaining stacks in the main inventory.
 */
public final class InventoryRefillController {
    private static final int HOTBAR_SIZE = 9;
    private static final int INVENTORY_SIZE = 36;
    private static final int REFILL_THRESHOLD = 5;

    private enum Category { COBWEB, TNT_MINECART, RAIL, POTION, FOOD }

    private InventoryRefillController() {}

    public static void tick(ServerPlayerEntity bot) {
        if (bot == null || !bot.isAlive()) return;
        PlayerInventory inventory = bot.getInventory();

        // Top up matching hotbar stacks first. Component equality prevents
        // unlike potion variants or differently enchanted items from merging.
        for (int hotbar = 0; hotbar < HOTBAR_SIZE; hotbar++) {
            ItemStack destination = inventory.getStack(hotbar);
            if (destination.isEmpty() || !isRefillable(destination)
                || destination.getCount() > REFILL_THRESHOLD
                || destination.getCount() >= destination.getMaxCount()) continue;

            for (int sourceSlot = HOTBAR_SIZE; sourceSlot < INVENTORY_SIZE; sourceSlot++) {
                ItemStack source = inventory.getStack(sourceSlot);
                if (source.isEmpty() || !ItemStack.areItemsAndComponentsEqual(destination, source)) continue;
                int amount = Math.min(destination.getMaxCount() - destination.getCount(), source.getCount());
                if (amount <= 0) continue;
                destination.increment(amount);
                source.decrement(amount);
                if (source.isEmpty()) inventory.setStack(sourceSlot, ItemStack.EMPTY);
                if (destination.getCount() > REFILL_THRESHOLD || destination.getCount() >= destination.getMaxCount()) break;
            }
        }

        // If a category has no hotbar copy at all, move one main-inventory stack
        // into an actually empty hotbar slot. The unused remainder stays put.
        ensureCategory(inventory, Category.COBWEB);
        ensureCategory(inventory, Category.TNT_MINECART);
        ensureCategory(inventory, Category.RAIL);
        ensurePotionVariants(inventory);
        ensureCategory(inventory, Category.FOOD);
        // Direct stack merges and moves must be marked dirty and synchronized,
        // otherwise the client hotbar can appear stale until another inventory action.
        inventory.markDirty();
        bot.playerScreenHandler.sendContentUpdates();
    }

    private static void ensureCategory(PlayerInventory inventory, Category category) {
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            if (matches(inventory.getStack(i), category)) return;
        }

        int emptyHotbar = -1;
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            if (inventory.getStack(i).isEmpty()) {
                emptyHotbar = i;
                break;
            }
        }
        if (emptyHotbar < 0) return;

        for (int source = HOTBAR_SIZE; source < INVENTORY_SIZE; source++) {
            ItemStack stack = inventory.getStack(source);
            if (!stack.isEmpty() && matches(stack, category)) {
                inventory.setStack(emptyHotbar, stack.copy());
                inventory.setStack(source, ItemStack.EMPTY);
                return;
            }
        }
    }

    private static void ensurePotionVariants(PlayerInventory inventory) {
        // Potions are normally unstackable and different potion contents are
        // distinct components, so refill each missing variant into its own slot.
        for (int source = HOTBAR_SIZE; source < INVENTORY_SIZE; source++) {
            ItemStack candidate = inventory.getStack(source);
            if (!isPotion(candidate)) continue;
            boolean alreadyInHotbar = false;
            for (int hotbar = 0; hotbar < HOTBAR_SIZE; hotbar++) {
                ItemStack existing = inventory.getStack(hotbar);
                if (!existing.isEmpty() && ItemStack.areItemsAndComponentsEqual(existing, candidate)) {
                    alreadyInHotbar = true;
                    break;
                }
            }
            if (alreadyInHotbar) continue;
            for (int hotbar = 0; hotbar < HOTBAR_SIZE; hotbar++) {
                if (inventory.getStack(hotbar).isEmpty()) {
                    inventory.setStack(hotbar, candidate.copy());
                    inventory.setStack(source, ItemStack.EMPTY);
                    break;
                }
            }
        }
    }

    private static boolean isPotion(ItemStack stack) {
        return !stack.isEmpty() && (stack.isOf(Items.POTION) || stack.isOf(Items.SPLASH_POTION)
            || stack.isOf(Items.LINGERING_POTION));
    }

    private static boolean isRefillable(ItemStack stack) {
        return matches(stack, Category.COBWEB) || matches(stack, Category.TNT_MINECART)
            || matches(stack, Category.RAIL) || matches(stack, Category.POTION)
            || matches(stack, Category.FOOD);
    }

    private static boolean matches(ItemStack stack, Category category) {
        if (stack == null || stack.isEmpty()) return false;
        String id = Registries.ITEM.getId(stack.getItem()).getPath();
        return switch (category) {
            case COBWEB -> stack.isOf(Items.COBWEB);
            case TNT_MINECART -> stack.isOf(Items.TNT_MINECART);
            case RAIL -> stack.isOf(Items.RAIL);
            case POTION -> stack.isOf(Items.POTION) || stack.isOf(Items.SPLASH_POTION)
                || stack.isOf(Items.LINGERING_POTION);
            case FOOD -> isFoodId(id);
        };
    }

    private static boolean isFoodId(String id) {
        return id.contains("apple") || id.contains("bread") || id.contains("beef")
            || id.contains("porkchop") || id.contains("chicken") || id.contains("mutton")
            || id.contains("rabbit") || id.contains("fish") || id.contains("potato")
            || id.contains("carrot") || id.contains("stew") || id.contains("cookie")
            || id.contains("melon") || id.contains("chorus_fruit") || id.contains("beetroot")
            || id.contains("pie") || id.contains("berries") || id.contains("kelp")
            || id.contains("honey_bottle") || id.contains("rotten_flesh") || id.contains("spider_eye");
    }
}
