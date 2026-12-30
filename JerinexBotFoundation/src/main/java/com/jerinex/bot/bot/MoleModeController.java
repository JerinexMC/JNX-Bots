package com.jerinex.bot.bot;

import net.minecraft.block.BlockState;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * Environment detection only. Mole Mode combat, movement, placement, mining,
 * healing, and knockback behaviors have been removed.
 */
public final class MoleModeController {
    private MoleModeController() {}

    /** Returns whether the bot is currently in a Mole-like underground environment. */
    public static boolean isActive(ServerPlayerEntity bot) {
        return bot != null && bot.isAlive() && isMoleEnvironment(bot);
    }

    private static boolean isMoleEnvironment(ServerPlayerEntity bot) {
        World world = bot.getEntityWorld();
        BlockPos origin = bot.getBlockPos();
        boolean underground = false;
        boolean nearbyWallOrGround = false;
        for (int x = -2; x <= 2; x++) {
            for (int y = -2; y <= 6; y++) {
                for (int z = -2; z <= 2; z++) {
                    BlockPos pos = origin.add(x, y, z);
                    BlockState block = world.getBlockState(pos);
                    if (block.isAir() || block.getCollisionShape(world, pos).isEmpty()) continue;
                    String id = Registries.BLOCK.getId(block.getBlock()).getPath();
                    boolean undergroundBlock = isProtectedMoleBlock(block) || id.contains("ore") || id.contains("deepslate")
                        || id.contains("andesite") || id.contains("diorite") || id.contains("granite")
                        || id.contains("tuff") || id.contains("calcite") || id.contains("dripstone")
                        || id.contains("netherrack") || id.contains("blackstone") || id.contains("basalt")
                        || id.contains("stone") || id.contains("gravel") || id.contains("dirt")
                        || id.contains("clay") || id.contains("terracotta");
                    if (undergroundBlock) underground = true;
                    if (Math.abs(x) <= 2 && Math.abs(z) <= 2 && y <= 2) nearbyWallOrGround = true;
                }
            }
        }
        boolean roofClose = false;
        for (int y = 1; y <= 6; y++) {
            BlockPos pos = origin.up(y);
            if (!world.getBlockState(pos).getCollisionShape(world, pos).isEmpty()) {
                roofClose = true;
                break;
            }
        }
        return underground && nearbyWallOrGround && roofClose;
    }

    private static boolean isProtectedMoleBlock(BlockState state) {
        String id = Registries.BLOCK.getId(state.getBlock()).getPath();
        return id.equals("obsidian") || id.equals("crying_obsidian")
            || id.equals("nether_wart_block") || id.equals("warped_wart_block")
            || id.endsWith("_wool");
    }
}
