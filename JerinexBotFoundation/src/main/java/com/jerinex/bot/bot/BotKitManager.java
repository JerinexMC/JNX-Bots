package com.jerinex.bot.bot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public final class BotKitManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = net.fabricmc.loader.api.FabricLoader.getInstance()
        .getConfigDir().resolve("jerinexbot-kits.json");
    private static final Map<String, JsonArray> CUSTOM_KITS = new TreeMap<>();
    private static boolean loaded;

    private static final List<String> BUILT_INS = List.of(
        "diasmp", "sword", "axe_shield", "netheritepot", "nethpot",
        "crystalpvp", "uhc", "mace", "elytramace", "spear_windcharge"
    );

    private BotKitManager() {}

    public static synchronized void create(String name, ServerPlayerEntity source, MinecraftServer server) {
        String key = normalize(name);
        RegistryOps<JsonElement> ops = RegistryOps.of(JsonOps.INSTANCE, server.getRegistryManager());
        JsonArray encoded = new JsonArray();
        var inventory = source.getInventory();
        for (int slot = 0; slot < inventory.size(); slot++) {
            ItemStack stack = inventory.getStack(slot);
            encoded.add(ItemStack.CODEC.encodeStart(ops, stack.copy()).getOrThrow());
        }
        ensureLoaded();
        CUSTOM_KITS.put(key, encoded);
        save();
    }

    public static synchronized boolean give(String kitName, ServerPlayerEntity bot, MinecraftServer server) {
        String key = normalize(kitName);
        ensureLoaded();
        if (CUSTOM_KITS.containsKey(key)) {
            RegistryOps<JsonElement> ops = RegistryOps.of(JsonOps.INSTANCE, server.getRegistryManager());
            JsonArray encoded = CUSTOM_KITS.get(key);
            var inventory = bot.getInventory();
            for (int slot = 0; slot < inventory.size(); slot++) inventory.setStack(slot, ItemStack.EMPTY);
            int count = Math.min(inventory.size(), encoded.size());
            for (int slot = 0; slot < count; slot++) {
                ItemStack stack = ItemStack.CODEC.parse(ops, encoded.get(slot)).getOrThrow();
                inventory.setStack(slot, stack.copy());
            }
            bot.getInventory().markDirty();
            return true;
        }
        if (!BUILT_INS.contains(key)) return false;
        applyBuiltIn(key, bot);
        return true;
    }

    public static synchronized boolean delete(String name) {
        ensureLoaded();
        boolean removed = CUSTOM_KITS.remove(normalize(name)) != null;
        if (removed) save();
        return removed;
    }

    public static synchronized List<String> names() {
        ensureLoaded();
        Set<String> names = new LinkedHashSet<>(BUILT_INS);
        names.addAll(CUSTOM_KITS.keySet());
        return names.stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    public static boolean isBuiltIn(String name) {
        return BUILT_INS.contains(normalize(name));
    }

    private static void applyBuiltIn(String name, ServerPlayerEntity bot) {
        var inventory = bot.getInventory();
        for (int slot = 0; slot < inventory.size(); slot++) inventory.setStack(slot, ItemStack.EMPTY);
        switch (name) {
            case "diasmp" -> {
                put(inventory, 0, Items.NETHERITE_SWORD, 1);
                put(inventory, 1, Items.NETHERITE_AXE, 1);
                put(inventory, 2, Items.GOLDEN_APPLE, 16);
                put(inventory, 3, Items.ENDER_PEARL, 16);
                put(inventory, 4, Items.TOTEM_OF_UNDYING, 1);
                put(inventory, 5, Items.COBWEB, 16);
                put(inventory, 6, Items.WIND_CHARGE, 64);
                put(inventory, 7, Items.WATER_BUCKET, 1);
                put(inventory, 8, Items.SHIELD, 1);
                putArmor(inventory, Items.NETHERITE_HELMET, Items.NETHERITE_CHESTPLATE,
                    Items.NETHERITE_LEGGINGS, Items.NETHERITE_BOOTS);
            }
            case "sword" -> {
                put(inventory, 0, Items.DIAMOND_SWORD, 1);
                put(inventory, 1, Items.GOLDEN_APPLE, 8);
                put(inventory, 2, Items.COBWEB, 4);
                put(inventory, 3, Items.WATER_BUCKET, 1);
                putArmor(inventory, Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE,
                    Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS);
            }
            case "axe_shield" -> {
                put(inventory, 0, Items.DIAMOND_AXE, 1);
                put(inventory, 1, Items.SHIELD, 1);
                put(inventory, 2, Items.GOLDEN_APPLE, 8);
                put(inventory, 3, Items.WATER_BUCKET, 1);
                putArmor(inventory, Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE,
                    Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS);
            }
            case "netheritepot", "nethpot" -> {
                put(inventory, 0, Items.NETHERITE_SWORD, 1);
                put(inventory, 1, Items.SPLASH_POTION, 16);
                put(inventory, 2, Items.GOLDEN_CARROT, 64);
                put(inventory, 3, Items.ENDER_PEARL, 16);
                put(inventory, 4, Items.TOTEM_OF_UNDYING, 1);
                putArmor(inventory, Items.NETHERITE_HELMET, Items.NETHERITE_CHESTPLATE,
                    Items.NETHERITE_LEGGINGS, Items.NETHERITE_BOOTS);
            }
            case "crystalpvp" -> {
                put(inventory, 0, Items.NETHERITE_SWORD, 1);
                put(inventory, 1, Items.OBSIDIAN, 64);
                put(inventory, 2, Items.END_CRYSTAL, 64);
                put(inventory, 3, Items.RESPAWN_ANCHOR, 64);
                put(inventory, 4, Items.GLOWSTONE, 64);
                put(inventory, 5, Items.TOTEM_OF_UNDYING, 1);
                put(inventory, 6, Items.ENDER_CHEST, 1);
                putArmor(inventory, Items.NETHERITE_HELMET, Items.NETHERITE_CHESTPLATE,
                    Items.NETHERITE_LEGGINGS, Items.NETHERITE_BOOTS);
            }
            case "uhc" -> {
                put(inventory, 0, Items.DIAMOND_SWORD, 1);
                put(inventory, 1, Items.BOW, 1);
                put(inventory, 2, Items.ARROW, 64);
                put(inventory, 3, Items.GOLDEN_APPLE, 16);
                put(inventory, 4, Items.WATER_BUCKET, 1);
                put(inventory, 5, Items.LAVA_BUCKET, 1);
                putArmor(inventory, Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE,
                    Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS);
            }
            case "mace" -> {
                put(inventory, 0, Items.MACE, 1);
                put(inventory, 1, Items.WIND_CHARGE, 64);
                put(inventory, 2, Items.ENDER_PEARL, 16);
                put(inventory, 3, Items.TOTEM_OF_UNDYING, 1);
                put(inventory, 4, Items.WATER_BUCKET, 1);
                putArmor(inventory, Items.NETHERITE_HELMET, Items.NETHERITE_CHESTPLATE,
                    Items.NETHERITE_LEGGINGS, Items.NETHERITE_BOOTS);
            }
            case "elytramace" -> {
                put(inventory, 0, Items.MACE, 1);
                put(inventory, 1, Items.WIND_CHARGE, 64);
                put(inventory, 2, Items.ELYTRA, 1);
                put(inventory, 3, Items.FIREWORK_ROCKET, 64);
                put(inventory, 4, Items.TOTEM_OF_UNDYING, 1);
                put(inventory, 5, Items.ENDER_PEARL, 16);
                put(inventory, 6, Items.NETHERITE_CHESTPLATE, 1);
                putArmor(inventory, Items.NETHERITE_HELMET, Items.NETHERITE_CHESTPLATE,
                    Items.NETHERITE_LEGGINGS, Items.NETHERITE_BOOTS);
            }
            case "spear_windcharge" -> {
                put(inventory, 0, Items.TRIDENT, 1);
                put(inventory, 1, Items.WIND_CHARGE, 64);
                put(inventory, 2, Items.SHIELD, 1);
                put(inventory, 3, Items.GOLDEN_APPLE, 8);
                put(inventory, 4, Items.ENDER_PEARL, 16);
                putArmor(inventory, Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE,
                    Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS);
            }
        }
        inventory.markDirty();
    }

    private static void put(net.minecraft.entity.player.PlayerInventory inventory, int slot, Item item, int count) {
        if (slot < inventory.size()) inventory.setStack(slot, new ItemStack(item, count));
    }

    private static void putArmor(net.minecraft.entity.player.PlayerInventory inventory,
                                 Item helmet, Item chest, Item legs, Item boots) {
        // Armor storage slots are boots, leggings, chestplate, helmet.
        put(inventory, 36, boots, 1);
        put(inventory, 37, legs, 1);
        put(inventory, 38, chest, 1);
        put(inventory, 39, helmet, 1);
    }

    private static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        try {
            if (!Files.exists(FILE)) return;
            JsonObject root = JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                if (entry.getValue().isJsonArray()) CUSTOM_KITS.put(normalize(entry.getKey()), entry.getValue().getAsJsonArray());
            }
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not load kits: " + exception.getMessage());
        }
    }

    private static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            JsonObject root = new JsonObject();
            CUSTOM_KITS.forEach(root::add);
            Files.writeString(FILE, GSON.toJson(root));
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not save kits: " + exception.getMessage());
        }
    }
}
