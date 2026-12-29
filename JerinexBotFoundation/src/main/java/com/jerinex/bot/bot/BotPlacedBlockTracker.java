package com.jerinex.bot.bot;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.Map;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** Tracks blocks explicitly placed by JNX bot controllers for /nexbot mapclean. */
public final class BotPlacedBlockTracker {
    private static final Map<net.minecraft.registry.RegistryKey<World>, Map<BlockPos, Block>> PLACED =
        new ConcurrentHashMap<>();
    private static final Map<net.minecraft.registry.RegistryKey<World>, Map<BlockPos, BlockState>> PLAYER_ORIGINALS =
        new ConcurrentHashMap<>();

    private static final ThreadLocal<Map<BlockPos, BlockState>> COMMAND_SNAPSHOT = new ThreadLocal<>();

    private BotPlacedBlockTracker() {}

    public static void record(World world, BlockPos pos) {
        if (world == null || pos == null || world.isClient()) return;
        PLACED.computeIfAbsent(world.getRegistryKey(), ignored -> new ConcurrentHashMap<>())
            .put(pos.toImmutable(), world.getBlockState(pos).getBlock());
    }

    /** Capture a setblock/fill region before the vanilla command mutates it. */
    public static void beginCommandChange(World world, Iterable<BlockPos> positions) {
        if (world == null || world.isClient()) return;
        Map<BlockPos, BlockState> snapshot = new HashMap<>();
        for (BlockPos pos : positions) snapshot.put(pos.toImmutable(), world.getBlockState(pos));
        COMMAND_SNAPSHOT.set(snapshot);
    }

    /** Track only positions actually changed by a successful setblock/fill command. */
    public static void finishCommandChange(World world) {
        if (world == null || world.isClient()) {
            COMMAND_SNAPSHOT.remove();
            return;
        }
        Map<BlockPos, BlockState> snapshot = COMMAND_SNAPSHOT.get();
        COMMAND_SNAPSHOT.remove();
        if (snapshot == null) return;
        for (Map.Entry<BlockPos, BlockState> entry : snapshot.entrySet()) {
            BlockPos pos = entry.getKey();
            BlockState current = world.getBlockState(pos);
            if (!current.equals(entry.getValue()) && !current.isAir()) {
                record(world, pos);
            }
        }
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
