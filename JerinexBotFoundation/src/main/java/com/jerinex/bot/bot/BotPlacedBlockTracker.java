package com.jerinex.bot.bot;

import net.minecraft.block.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Tracks blocks explicitly placed by JNX bot controllers for /nexbot mapclean. */
public final class BotPlacedBlockTracker {
    private static final Map<net.minecraft.registry.RegistryKey<World>, Set<BlockPos>> PLACED = new ConcurrentHashMap<>();

    private BotPlacedBlockTracker() {}

    public static void record(World world, BlockPos pos) {
        if (world == null || pos == null || world.isClient()) return;
        PLACED.computeIfAbsent(world.getRegistryKey(), ignored -> ConcurrentHashMap.newKeySet())
            .add(pos.toImmutable());
    }

    public static int clearAll(MinecraftServer server) {
        int cleared = 0;
        for (ServerWorld world : server.getWorlds()) {
            Set<BlockPos> positions = PLACED.remove(world.getRegistryKey());
            if (positions == null) continue;
            for (BlockPos pos : positions) {
                if (!world.getBlockState(pos).isAir()) {
                    if (world.setBlockState(pos, Blocks.AIR.getDefaultState(), 3)) cleared++;
                }
            }
        }
        PLACED.clear();
        return cleared;
    }
}
