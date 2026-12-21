package com.jerinex.bot.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

public final class BotConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance()
        .getConfigDir().resolve("jerinexbot.json");

    private static BotConfig INSTANCE = new BotConfig();

    public boolean showStatusMessages = true;
    public boolean debugLogging = false;
    public boolean showNameTags = true;
    public boolean swordAutoTargetEnabled = true;
    public boolean swordAutoAttackEnabled = true;
    public boolean autoArmorEnabled = true;
    public double swordAutoAttackRange = 3.0;
    public double maxTargetDistance = 32.0;

    private BotConfig() {}

    public static void setSwordAutoAttackRange(double value) {
        INSTANCE.swordAutoAttackRange = Math.max(2.0, Math.min(6.0, value));
        save();
    }

    public static BotConfig get() {
        return INSTANCE;
    }

    public static void load() {
        try {
            if (Files.exists(FILE)) {
                BotConfig loaded = GSON.fromJson(Files.readString(FILE), BotConfig.class);
                if (loaded != null) INSTANCE = loaded;
            }
            save();
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not load config: " + exception.getMessage());
            INSTANCE = new BotConfig();
        }
    }

    public static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(INSTANCE));
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not save config: " + exception.getMessage());
        }
    }

    public static boolean toggle(String key) {
        switch (key) {
            case "show-status-messages" -> INSTANCE.showStatusMessages = !INSTANCE.showStatusMessages;
            case "debug-logging" -> INSTANCE.debugLogging = !INSTANCE.debugLogging;
            case "show-name-tags" -> INSTANCE.showNameTags = !INSTANCE.showNameTags;
            case "sword-auto-target" -> INSTANCE.swordAutoTargetEnabled = !INSTANCE.swordAutoTargetEnabled;
            case "sword-auto-attack" -> INSTANCE.swordAutoAttackEnabled = !INSTANCE.swordAutoAttackEnabled;
            case "auto-armor" -> INSTANCE.autoArmorEnabled = !INSTANCE.autoArmorEnabled;
            default -> { return false; }
        }
        save();
        return true;
    }

    public static boolean value(String key) {
        return switch (key) {
            case "show-status-messages" -> INSTANCE.showStatusMessages;
            case "debug-logging" -> INSTANCE.debugLogging;
            case "show-name-tags" -> INSTANCE.showNameTags;
            case "sword-auto-target" -> INSTANCE.swordAutoTargetEnabled;
            case "sword-auto-attack" -> INSTANCE.swordAutoAttackEnabled;
            case "auto-armor" -> INSTANCE.autoArmorEnabled;
            default -> false;
        };
    }
}
