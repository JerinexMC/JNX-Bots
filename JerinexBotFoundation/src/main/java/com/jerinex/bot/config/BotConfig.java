package com.jerinex.bot.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

public final class BotConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("jerinexbot.json");
    private static BotConfig INSTANCE = new BotConfig();
    private static final java.util.Map<String, BotConfig> PRESETS = new java.util.concurrent.ConcurrentHashMap<>();

    public boolean combatEnabled = true;
    public boolean showStatusMessages = true;
    public boolean debugLogging = false;
    public boolean showNameTags = true;
    public boolean swordAutoTargetEnabled = true;
    public boolean swordAutoAttackEnabled = true;
    public boolean targetBots = true;
    public boolean autoArmorEnabled = true;
    public boolean autoPotsEnabled = true;
    public boolean revengeEnabled = true;
    public boolean shieldingEnabled = true;
    public boolean firstEncounterShielding = true;
    public boolean autoShieldBreak = true;
    public boolean bunnyhopEnabled = true;
    public boolean stunEnabled = true;
    public double swordAutoAttackRange = 3.0;
    public double maxTargetDistance = 32.0;
    public int cartCooldownSeconds = 30;
    public int maceCooldownSeconds = 10;

    // Sword-kit movement defaults requested by the user.
    public boolean strafing = true;
    public boolean wTap = true;
    public boolean sTap = true;
    public boolean aTap = true;
    public boolean dTap = true;
    public int wTapTicks = 3;
    public int sTapTicks = 3;
    public int aTapTicks = 3;
    public int dTapTicks = 3;
    public boolean pCrit = true;
    public boolean uppercut = true;
    public boolean sideHits = true;
    public boolean jukes = true;
    public boolean backawayJuke = true;
    public int backawayMinTicks = 3;
    public int backawayMaxTicks = 10;
    public boolean hitSelect = true;
    public boolean jumpReset = true;
    public String jumpResetMode = "SMART";
    public boolean fallingSprintHitTech = true;
    public boolean disengaging = true;
    public int disengageMinTicks = 5;
    public int disengageMaxTicks = 8;
    public boolean backstab = true;
    public boolean sneakHit = true;
    public boolean strafingAimMiss = true;
    public int aimDisableDuration = 5;
    public int firstEncounterDelayMinMs = 285;
    public int firstEncounterDelayMaxMs = 285;
    public int airborneEncounterDelayMs = 340;
    public float airborneEncounterDelayChance = 0.75f;
    public int uppercutMinHits = 3;
    public int uppercutMaxHits = 7;
    public int sneakHitMinTicks = 3;
    public int sneakHitMaxTicks = 5;
    public float sneakHitFollowupChance = 0.50f;
    public float sneakHitPunishMissChance = 0.75f;
    public double firstEncounterRangeMin = 3.3;
    public double firstEncounterRangeMax = 4.0;
    public int aimTurnMultiplier = 100;

    private BotConfig() {}

    public static BotConfig get() { return INSTANCE; }

    public static BotConfig forBot(String botName) {
        String difficulty = com.jerinex.bot.bot.BotManager.difficulty(botName);
        if (difficulty == null || difficulty.equals("default")) return INSTANCE;
        return PRESETS.computeIfAbsent(difficulty, BotConfig::createPreset);
    }

    private static BotConfig createPreset(String difficulty) {
        BotConfig profile = GSON.fromJson(GSON.toJson(INSTANCE), BotConfig.class);
        switch (difficulty) {
            case "easy" -> {
                profile.strafing = false; profile.uppercut = false; profile.sideHits = true;
                profile.jukes = true; profile.backawayJuke = true; profile.hitSelect = false;
                profile.jumpReset = false; profile.fallingSprintHitTech = false;
                profile.disengaging = true; profile.sneakHit = false;
                profile.swordAutoAttackRange = 2.0;
                profile.firstEncounterDelayMinMs = 350; profile.firstEncounterDelayMaxMs = 450;
                profile.aimTurnMultiplier = 33;
            }
            case "medium" -> {
                profile.strafing = true; profile.uppercut = false; profile.sideHits = true;
                profile.jukes = true; profile.backawayJuke = true; profile.hitSelect = false;
                profile.jumpReset = false; profile.fallingSprintHitTech = true;
                profile.disengaging = true; profile.sneakHit = true;
                profile.swordAutoAttackRange = 2.5;
                profile.firstEncounterDelayMinMs = 285; profile.firstEncounterDelayMaxMs = 315;
            }
            case "hard", "smart" -> {
                profile.strafing = true; profile.uppercut = true; profile.sideHits = true;
                profile.jukes = true; profile.backawayJuke = true; profile.hitSelect = true;
                profile.jumpReset = true; profile.fallingSprintHitTech = true;
                profile.disengaging = true; profile.sneakHit = true;
                profile.swordAutoAttackRange = 3.0;
                profile.firstEncounterDelayMinMs = 270; profile.firstEncounterDelayMaxMs = 270;
                if (difficulty.equals("smart")) {
                    profile.pCrit = true;
                    profile.uppercut = false;
                    profile.backawayJuke = true;
                    profile.strafing = true;
                }
            }
            default -> { return INSTANCE; }
        }
        profile.stunEnabled = INSTANCE.stunEnabled;
        if (difficulty.equals("easy")) profile.stunEnabled = false;
        profile.showStatusMessages = true;
        profile.debugLogging = false;
        profile.showNameTags = true;
        profile.swordAutoTargetEnabled = true;
        profile.swordAutoAttackEnabled = true;
        profile.autoArmorEnabled = true;
        profile.maxTargetDistance = 32.0;
        profile.jumpResetMode = "SMART";
        profile.disengageMinTicks = 5; profile.disengageMaxTicks = 8;
        profile.backawayMinTicks = 3; profile.backawayMaxTicks = 10;
        profile.wTapTicks = profile.sTapTicks = profile.aTapTicks = profile.dTapTicks = 3;
        if (difficulty.equals("medium") || difficulty.equals("hard")) {
            profile.wTap = profile.sTap = profile.aTap = profile.dTap = true;
            profile.pCrit = true;
        }
        return profile;
    }

    public static void setSwordAutoAttackRange(double value) {
        INSTANCE.swordAutoAttackRange = Math.max(2.0, Math.min(6.0, value));
        PRESETS.clear();
        save();
    }

    public static void setMaxTargetDistance(double value) {
        INSTANCE.maxTargetDistance = Math.max(4.0, Math.min(128.0, value));
        PRESETS.clear();
        save();
    }

    public static void setTapTicks(String tap, int ticks) {
        int value = Math.max(1, Math.min(5, ticks));
        switch (tap.toLowerCase(java.util.Locale.ROOT)) {
            case "w" -> INSTANCE.wTapTicks = value;
            case "s" -> INSTANCE.sTapTicks = value;
            case "a" -> INSTANCE.aTapTicks = value;
            case "d" -> INSTANCE.dTapTicks = value;
            default -> { return; }
        }
        PRESETS.clear();
        save();
    }

    public static void setJumpResetMode(String mode) {
        if (mode == null) return;
        String normalized = mode.toUpperCase(java.util.Locale.ROOT);
        if (!normalized.equals("SMART") && !normalized.equals("RANDOM") && !normalized.equals("ALWAYS")) return;
        INSTANCE.jumpResetMode = normalized;
        PRESETS.clear();
        save();
    }

    public static void setBackawayRange(int min, int max) {
        INSTANCE.backawayMinTicks = Math.max(1, Math.min(20, min));
        INSTANCE.backawayMaxTicks = Math.max(INSTANCE.backawayMinTicks, Math.min(30, max));
        PRESETS.clear();
        save();
    }

    public static void load() {
        try {
            if (Files.exists(FILE)) {
                BotConfig loaded = GSON.fromJson(Files.readString(FILE), BotConfig.class);
                if (loaded != null) INSTANCE = loaded;
            }
            // Keep values from older config files valid and preserve requested defaults.
            if (INSTANCE.jumpResetMode == null) INSTANCE.jumpResetMode = "SMART";
            INSTANCE.wTapTicks = clamp(INSTANCE.wTapTicks, 1, 5);
            INSTANCE.sTapTicks = clamp(INSTANCE.sTapTicks, 1, 5);
            INSTANCE.aTapTicks = clamp(INSTANCE.aTapTicks, 1, 5);
            INSTANCE.dTapTicks = clamp(INSTANCE.dTapTicks, 1, 5);
            INSTANCE.cartCooldownSeconds = clamp(INSTANCE.cartCooldownSeconds, 0, 3600);
            INSTANCE.maceCooldownSeconds = clamp(INSTANCE.maceCooldownSeconds, 0, 3600);
            save();
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not load config: " + exception.getMessage());
            INSTANCE = new BotConfig();
        }
    }

    private static int clamp(int n, int min, int max) { return Math.max(min, Math.min(max, n)); }

    public static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(INSTANCE));
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not save config: " + exception.getMessage());
        }
    }

    public static void setMaceCooldownSeconds(int seconds) {
        INSTANCE.maceCooldownSeconds = clamp(seconds, 0, 3600);
        save();
    }

    public static int getMaceCooldownSeconds() {
        return INSTANCE.maceCooldownSeconds;
    }

    public static void setCartCooldownSeconds(int seconds) {
        INSTANCE.cartCooldownSeconds = clamp(seconds, 0, 3600);
        save();
    }

    public static void setToggle(String key, boolean enabled) {
        switch (key) {
            case "combat" -> INSTANCE.combatEnabled = enabled;
            case "show-status-messages" -> INSTANCE.showStatusMessages = enabled;
            case "debug-logging" -> INSTANCE.debugLogging = enabled;
            case "show-name-tags" -> INSTANCE.showNameTags = enabled;
            case "sword-auto-target" -> INSTANCE.swordAutoTargetEnabled = enabled;
            case "sword-auto-attack" -> INSTANCE.swordAutoAttackEnabled = enabled;
            case "auto-armor" -> INSTANCE.autoArmorEnabled = enabled;
            case "auto-pots" -> INSTANCE.autoPotsEnabled = enabled;
            case "revenge" -> INSTANCE.revengeEnabled = enabled;
            case "shielding" -> INSTANCE.shieldingEnabled = enabled;
            case "first-encounter-shielding" -> INSTANCE.firstEncounterShielding = enabled;
            case "auto-shield-break" -> INSTANCE.autoShieldBreak = enabled;
            case "bunnyhop" -> INSTANCE.bunnyhopEnabled = enabled;
            case "stun" -> INSTANCE.stunEnabled = enabled;
            case "target-bots" -> INSTANCE.targetBots = enabled;
            case "strafing" -> INSTANCE.strafing = enabled;
            case "w-tap" -> INSTANCE.wTap = enabled;
            case "s-tap" -> INSTANCE.sTap = enabled;
            case "a-tap" -> INSTANCE.aTap = enabled;
            case "d-tap" -> INSTANCE.dTap = enabled;
            case "p-crit" -> INSTANCE.pCrit = enabled;
            case "uppercut" -> INSTANCE.uppercut = enabled;
            case "side-hits" -> INSTANCE.sideHits = enabled;
            case "jukes" -> INSTANCE.jukes = enabled;
            case "backaway-juke" -> INSTANCE.backawayJuke = enabled;
            case "hit-select" -> INSTANCE.hitSelect = enabled;
            case "jump-reset" -> INSTANCE.jumpReset = enabled;
            case "falling-sprint-hit-tech" -> INSTANCE.fallingSprintHitTech = enabled;
            case "disengaging" -> INSTANCE.disengaging = enabled;
            case "backstab" -> INSTANCE.backstab = enabled;
            case "sneak-hit" -> INSTANCE.sneakHit = enabled;
            case "strafing-aim-miss" -> INSTANCE.strafingAimMiss = enabled;
            default -> { return; }
        }
        PRESETS.clear();
        save();
    }

    public static boolean toggle(String key) {
        switch (key) {
            case "combat" -> INSTANCE.combatEnabled = !INSTANCE.combatEnabled;
            case "show-status-messages" -> INSTANCE.showStatusMessages = !INSTANCE.showStatusMessages;
            case "debug-logging" -> INSTANCE.debugLogging = !INSTANCE.debugLogging;
            case "show-name-tags" -> INSTANCE.showNameTags = !INSTANCE.showNameTags;
            case "sword-auto-target" -> INSTANCE.swordAutoTargetEnabled = !INSTANCE.swordAutoTargetEnabled;
            case "sword-auto-attack" -> INSTANCE.swordAutoAttackEnabled = !INSTANCE.swordAutoAttackEnabled;
            case "auto-armor" -> INSTANCE.autoArmorEnabled = !INSTANCE.autoArmorEnabled;
            case "auto-pots" -> INSTANCE.autoPotsEnabled = !INSTANCE.autoPotsEnabled;
            case "revenge" -> INSTANCE.revengeEnabled = !INSTANCE.revengeEnabled;
            case "shielding" -> INSTANCE.shieldingEnabled = !INSTANCE.shieldingEnabled;
            case "first-encounter-shielding" -> INSTANCE.firstEncounterShielding = !INSTANCE.firstEncounterShielding;
            case "auto-shield-break" -> INSTANCE.autoShieldBreak = !INSTANCE.autoShieldBreak;
            case "bunnyhop" -> INSTANCE.bunnyhopEnabled = !INSTANCE.bunnyhopEnabled;
            case "stun" -> INSTANCE.stunEnabled = !INSTANCE.stunEnabled;
            case "target-bots" -> INSTANCE.targetBots = !INSTANCE.targetBots;
            case "strafing" -> INSTANCE.strafing = !INSTANCE.strafing;
            case "w-tap" -> INSTANCE.wTap = !INSTANCE.wTap;
            case "s-tap" -> INSTANCE.sTap = !INSTANCE.sTap;
            case "a-tap" -> INSTANCE.aTap = !INSTANCE.aTap;
            case "d-tap" -> INSTANCE.dTap = !INSTANCE.dTap;
            case "p-crit" -> INSTANCE.pCrit = !INSTANCE.pCrit;
            case "uppercut" -> INSTANCE.uppercut = !INSTANCE.uppercut;
            case "side-hits" -> INSTANCE.sideHits = !INSTANCE.sideHits;
            case "jukes" -> INSTANCE.jukes = !INSTANCE.jukes;
            case "backaway-juke" -> INSTANCE.backawayJuke = !INSTANCE.backawayJuke;
            case "hit-select" -> INSTANCE.hitSelect = !INSTANCE.hitSelect;
            case "jump-reset" -> INSTANCE.jumpReset = !INSTANCE.jumpReset;
            case "falling-sprint-hit-tech" -> INSTANCE.fallingSprintHitTech = !INSTANCE.fallingSprintHitTech;
            case "disengaging" -> INSTANCE.disengaging = !INSTANCE.disengaging;
            case "backstab" -> INSTANCE.backstab = !INSTANCE.backstab;
            case "sneak-hit" -> INSTANCE.sneakHit = !INSTANCE.sneakHit;
            case "strafing-aim-miss" -> INSTANCE.strafingAimMiss = !INSTANCE.strafingAimMiss;
            default -> { return false; }
        }
        PRESETS.clear();
        save();
        return true;
    }

    public static boolean value(String key) {
        return switch (key) {
            case "combat" -> INSTANCE.combatEnabled;
            case "show-status-messages" -> INSTANCE.showStatusMessages;
            case "debug-logging" -> INSTANCE.debugLogging;
            case "show-name-tags" -> INSTANCE.showNameTags;
            case "sword-auto-target" -> INSTANCE.swordAutoTargetEnabled;
            case "sword-auto-attack" -> INSTANCE.swordAutoAttackEnabled;
            case "auto-armor" -> INSTANCE.autoArmorEnabled;
            case "auto-pots" -> INSTANCE.autoPotsEnabled;
            case "revenge" -> INSTANCE.revengeEnabled;
            case "shielding" -> INSTANCE.shieldingEnabled;
            case "first-encounter-shielding" -> INSTANCE.firstEncounterShielding;
            case "auto-shield-break" -> INSTANCE.autoShieldBreak;
            case "bunnyhop" -> INSTANCE.bunnyhopEnabled;
            case "stun" -> INSTANCE.stunEnabled;
            case "target-bots" -> INSTANCE.targetBots;
            case "strafing" -> INSTANCE.strafing;
            case "w-tap" -> INSTANCE.wTap;
            case "s-tap" -> INSTANCE.sTap;
            case "a-tap" -> INSTANCE.aTap;
            case "d-tap" -> INSTANCE.dTap;
            case "p-crit" -> INSTANCE.pCrit;
            case "uppercut" -> INSTANCE.uppercut;
            case "side-hits" -> INSTANCE.sideHits;
            case "jukes" -> INSTANCE.jukes;
            case "backaway-juke" -> INSTANCE.backawayJuke;
            case "hit-select" -> INSTANCE.hitSelect;
            case "jump-reset" -> INSTANCE.jumpReset;
            case "falling-sprint-hit-tech" -> INSTANCE.fallingSprintHitTech;
            case "disengaging" -> INSTANCE.disengaging;
            case "backstab" -> INSTANCE.backstab;
            case "sneak-hit" -> INSTANCE.sneakHit;
            case "strafing-aim-miss" -> INSTANCE.strafingAimMiss;
            default -> false;
        };
    }
}