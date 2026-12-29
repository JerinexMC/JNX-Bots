package com.jerinex.bot.bot;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Tracks blocks explicitly placed by JNX bot controllers for /nexbot mapclean. */
public final class BotPlacedBlockTracker {
    private static final Map<net.minecraft.registry.RegistryKey<World>, Map<BlockPos, Block>> PLACED =
        new ConcurrentHashMap<>();
    private static final Map<net.minecraft.registry.RegistryKey<World>, Map<BlockPos, BlockState>> PLAYER_ORIGINALS =
        new ConcurrentHashMap<>();

    private BotPlacedBlockTracker() {}

    public static void record(World world, BlockPos pos) {
        if (world == null || pos == null || world.isClient()) return;
        PLACED.computeIfAbsent(world.getRegistryKey(), ignored -> new ConcurrentHashMap<>())
            .put(pos.toImmutable(), world.getBlockState(pos).getBlock());
    }

    /** Remember the pre-placement state so mapclean only clears a block if placement changed it. */
    public static void recordPlayerPlacement(World world, BlockPos pos) {
        if (world == null || pos == null || world.isClient()) return;
        PLAYER_ORIGINALS.computeIfAbsent(world.getRegistryKey(), ignored -> new ConcurrentHashMap<>())
            .putIfAbsent(pos.toImmutable(), world.getBlockState(pos));
    }

    public static int clearAll(MinecraftServer server) {
        int cleared = 0;
        for (ServerWorld world : server.getWorlds()) {
            Map<BlockPos, Block> positions = PLACED.remove(world.getRegistryKey());
            if (positions == null) continue;
            for (Map.Entry<BlockPos, Block> entry : positions.entrySet()) {
                BlockPos pos = entry.getKey();
                // Do not erase a different block another player placed over the bot's old block.
                if (world.getBlockState(pos).getBlock() == entry.getValue()
                    && !entry.getValue().equals(Blocks.AIR)
                    && world.setBlockState(pos, Blocks.AIR.getDefaultState(), 3)) {
                    cleared++;
                }
            }
        }
        for (ServerWorld world : server.getWorlds()) {
            Map<BlockPos, BlockState> originals = PLAYER_ORIGINALS.remove(world.getRegistryKey());
            if (originals == null) continue;
            for (Map.Entry<BlockPos, BlockState> entry : originals.entrySet()) {
                BlockPos pos = entry.getKey();
                BlockState current = world.getBlockState(pos);
                if (!current.isAir() && !current.equals(entry.getValue())
                    && world.setBlockState(pos, Blocks.AIR.getDefaultState(), 3)) {
                    cleared++;
                }
            }
        }
        PLACED.clear();
        PLAYER_ORIGINALS.clear();
        return cleared;
    }
}
