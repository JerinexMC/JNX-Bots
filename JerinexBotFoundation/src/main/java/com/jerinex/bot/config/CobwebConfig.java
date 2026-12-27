package com.jerinex.bot.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Per-difficulty cobweb and watering preferences. */
public final class CobwebConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("jerinexbot-cobwebs.json");
    private static final Map<String, Profile> PROFILES = new HashMap<>();

    public static final class Profile {
        public boolean hitweb = true;
        public int hitwebChance = 75;
        public boolean stunWeb = true;
        public int stunWebChance = 85;
        public boolean headweb = true;
        public boolean counterweb = true;
        public boolean predictWeb = true;
        public boolean webBubble = true;
        public boolean pressurePlateWebbing = true;
        public boolean wateringAway = true;
    }

    private CobwebConfig() {}

    public static synchronized Profile forDifficulty(String difficulty) {
        String key = normalize(difficulty);
        return PROFILES.computeIfAbsent(key, ignored -> new Profile());
    }

    public static synchronized void toggle(String difficulty, String setting) {
        Profile p = forDifficulty(difficulty);
        switch (setting) {
            case "hitweb" -> p.hitweb = !p.hitweb;
            case "stunweb" -> p.stunWeb = !p.stunWeb;
            case "headweb" -> p.headweb = !p.headweb;
            case "counterweb" -> p.counterweb = !p.counterweb;
            case "predictweb" -> p.predictWeb = !p.predictWeb;
            case "webbubble" -> p.webBubble = !p.webBubble;
            case "pressureplate" -> p.pressurePlateWebbing = !p.pressurePlateWebbing;
            case "watering" -> p.wateringAway = !p.wateringAway;
            default -> { return; }
        }
        save();
    }

    public static synchronized void setChance(String difficulty, String setting, int chance) {
        int value = Math.max(0, Math.min(100, chance));
        Profile p = forDifficulty(difficulty);
        if ("hitweb".equals(setting)) p.hitwebChance = value;
        else if ("stunweb".equals(setting) && (value == 10 || value == 35 || value == 50 || value == 68 || value == 75 || value == 85 || value == 100)) p.stunWebChance = value;
        save();
    }

    public static synchronized void load() {
        try {
            boolean hasSavedMediumProfile = false;
            if (Files.exists(FILE)) {
                Map<String, Profile> loaded = GSON.fromJson(Files.readString(FILE),
                    new com.google.gson.reflect.TypeToken<Map<String, Profile>>() {}.getType());
                if (loaded != null) {
                    Profile savedMedium = loaded.get("medium");
                    hasSavedMediumProfile = savedMedium != null;
                    if (savedMedium != null && savedMedium.hitwebChance == 75 && savedMedium.stunWebChance == 85) {
                        savedMedium.hitwebChance = 60;
                        savedMedium.stunWebChance = 68;
                    }
                    PROFILES.putAll(loaded);
                }
            }
            for (String difficulty : new String[]{"easy", "medium", "hard"}) {
                Profile p = forDifficulty(difficulty);
                if (difficulty.equals("medium") && !hasSavedMediumProfile) {
                    p.hitwebChance = 60; // 20% less than the normal 75% hitweb chance.
                    p.stunWebChance = 68; // 20% less than the normal 85% stunweb chance.
                }
                p.hitwebChance = Math.max(0, Math.min(100, p.hitwebChance));
                if (!(p.stunWebChance == 10 || p.stunWebChance == 35 || p.stunWebChance == 50
                    || p.stunWebChance == 68 || p.stunWebChance == 75 || p.stunWebChance == 85 || p.stunWebChance == 100)) p.stunWebChance = 85;
            }
            save();
        } catch (Exception e) {
            System.err.println("[JerinexBot] Could not load cobweb config: " + e.getMessage());
        }
    }

    public static synchronized void save() {
        try {
            Files.createDirectories(FILE.getParent());
            Files.writeString(FILE, GSON.toJson(PROFILES));
        } catch (Exception e) {
            System.err.println("[JerinexBot] Could not save cobweb config: " + e.getMessage());
        }
    }

    private static String normalize(String difficulty) {
        if (difficulty == null) return "easy";
        String value = difficulty.toLowerCase(java.util.Locale.ROOT);
        return value.equals("medium") || value.equals("hard") ? value : "easy";
    }
}
