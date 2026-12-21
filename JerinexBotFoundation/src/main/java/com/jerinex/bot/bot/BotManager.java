package com.jerinex.bot.bot;

import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class BotManager {
    private static final Map<String, FakePlayer> BOTS = new ConcurrentHashMap<>();

    private BotManager() {}

    public static FakePlayer spawn(String name, ServerPlayerEntity owner) {
        String key = normalize(name);
        if (BOTS.containsKey(key)) {
            throw new IllegalArgumentException("A bot with that name already exists.");
        }

        ServerWorld world = (ServerWorld) owner.getEntityWorld();
        GameProfile profile = new GameProfile(UUID.randomUUID(), name);
        FakePlayer bot = FakePlayer.get(world, profile);

        bot.refreshPositionAndAngles(
            owner.getX() + 1.5,
            owner.getY(),
            owner.getZ() + 1.5,
            owner.getYaw(),
            owner.getPitch()
        );

        if (!world.spawnEntity(bot)) {
            throw new IllegalStateException("The server refused to spawn the bot.");
        }

        BOTS.put(key, bot);
        return bot;
    }

    public static FakePlayer remove(String name) {
        FakePlayer bot = BOTS.remove(normalize(name));
        if (bot != null) {
            bot.discard();
        }
        return bot;
    }

    public static FakePlayer get(String name) {
        return BOTS.get(normalize(name));
    }

    public static Collection<FakePlayer> all() {
        return ListCopy.copy(BOTS.values());
    }

    public static void removeAll() {
        for (FakePlayer bot : BOTS.values()) {
            bot.discard();
        }
        BOTS.clear();
    }

    private static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static final class ListCopy {
        private static <T> Collection<T> copy(Collection<T> values) {
            return java.util.List.copyOf(values);
        }
    }
}
