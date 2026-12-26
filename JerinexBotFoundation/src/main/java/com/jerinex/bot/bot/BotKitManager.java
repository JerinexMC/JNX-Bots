package com.jerinex.bot.bot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

public final class BotKitManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = net.fabricmc.loader.api.FabricLoader.getInstance()
        .getConfigDir().resolve("jerinexbot-kits.json");
    private static final Map<String, JsonArray> CUSTOM_KITS = new TreeMap<>();
    private static boolean loaded;

    private BotKitManager() {}

    public static synchronized boolean create(String name, ServerPlayerEntity source, MinecraftServer server) {
        if (name == null || name.isBlank() || source == null || server == null) return false;
        try {
            String key = normalize(name);
            RegistryOps<JsonElement> ops = RegistryOps.of(JsonOps.INSTANCE, server.getRegistryManager());
            JsonArray encoded = new JsonArray();
            var inventory = source.getInventory();
            for (int slot = 0; slot < inventory.size(); slot++) {
                ItemStack stack = inventory.getStack(slot);
                encoded.add(ItemStack.CODEC.encodeStart(ops, stack.copy()).getOrThrow());
            }
            ensureLoaded(); CUSTOM_KITS.put(key, encoded);
            if (!save()) return false;
            return true;
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not create kit '" + name + "':");
            exception.printStackTrace(System.err);
            return false;
        }
    }

    /** Applies a saved kit to any online player, including real players and registered bots. */
    public static synchronized boolean give(String kitName, ServerPlayerEntity recipient, MinecraftServer server) {
        String key = normalize(kitName);
        ensureLoaded();
        JsonArray encoded = CUSTOM_KITS.get(key);
        if (encoded == null || recipient == null) return false;

        try {
            RegistryOps<JsonElement> ops = RegistryOps.of(JsonOps.INSTANCE, server.getRegistryManager());
            var inventory = recipient.getInventory();
            java.util.List<ItemStack> decoded = new java.util.ArrayList<>();
            int count = Math.min(inventory.size(), encoded.size());
            for (int slot = 0; slot < count; slot++) decoded.add(ItemStack.CODEC.parse(ops, encoded.get(slot)).getOrThrow().copy());
            for (int slot = 0; slot < inventory.size(); slot++) inventory.setStack(slot, ItemStack.EMPTY);
            for (int slot = 0; slot < decoded.size(); slot++) inventory.setStack(slot, decoded.get(slot));
            inventory.markDirty(); recipient.playerScreenHandler.sendContentUpdates(); return true;
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not give kit '" + kitName + "': " + exception.getMessage());
            return false;
        }
    }

    public static synchronized boolean delete(String name) {
        ensureLoaded();
        boolean removed = CUSTOM_KITS.remove(normalize(name)) != null;
        if (removed) save();
        return removed;
    }

    public static synchronized java.util.List<String> names() {
        ensureLoaded();
        return CUSTOM_KITS.keySet().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    /** No preset kits are shipped; all kit names are user-created. */
    public static boolean isBuiltIn(String name) {
        return false;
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
                if (entry.getValue().isJsonArray()) {
                    CUSTOM_KITS.put(normalize(entry.getKey()), entry.getValue().getAsJsonArray());
                }
            }
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not load kits: " + exception.getMessage());
        }
    }

    private static boolean save() {
        try {
            Files.createDirectories(FILE.getParent());
            JsonObject root = new JsonObject();
            CUSTOM_KITS.forEach(root::add);
            Files.writeString(FILE, GSON.toJson(root));
            return true;
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not save kits to " + FILE + ":");
            exception.printStackTrace(System.err);
            return false;
        }
    }
}
