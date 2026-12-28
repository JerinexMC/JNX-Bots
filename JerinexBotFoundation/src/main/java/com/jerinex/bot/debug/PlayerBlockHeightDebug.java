package com.jerinex.bot.debug;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.block.BlockState;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Reports the vertical height of blocks placed by real players, not just bots. */
public final class PlayerBlockHeightDebug {
    private record Pending(ServerWorld world, BlockPos pos, net.minecraft.block.Block block,
                           int playerFeetY, BlockPos playerFeetPos, long checkAtTick) {}
    private static final Map<UUID, Pending> PENDING = new ConcurrentHashMap<>();

    private PlayerBlockHeightDebug() {}

    public static void register() {
        UseBlockCallback.EVENT.register((PlayerEntity player, net.minecraft.world.World world,
                                         net.minecraft.util.Hand hand,
                                         net.minecraft.util.hit.BlockHitResult hit) -> {
            if (!(player instanceof ServerPlayerEntity serverPlayer)
                || !(world instanceof ServerWorld serverWorld)) return ActionResult.PASS;
            ItemStack held = player.getStackInHand(hand);
            if (!(held.getItem() instanceof BlockItem blockItem)) return ActionResult.PASS;
            BlockPos placePos = hit.getBlockPos().offset(hit.getSide()).toImmutable();
            BlockPos feetPos = player.getBlockPos().toImmutable();
            PENDING.put(player.getUuid(), new Pending(serverWorld, placePos,
                blockItem.getBlock(), feetPos.getY(), feetPos, serverWorld.getTime() + 1L));
            return ActionResult.PASS;
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (var entry : PENDING.entrySet()) {
                UUID playerId = entry.getKey();
                Pending pending = entry.getValue();
                if (pending.world().getTime() < pending.checkAtTick()) continue;
                PENDING.remove(playerId, pending);
                ServerPlayerEntity player = pending.world().getServer().getPlayerManager().getPlayer(playerId);
                if (player == null || player.getEntityWorld() != pending.world()) continue;
                BlockState placed = pending.world().getBlockState(pending.pos());
                if (!placed.isOf(pending.block())) continue;

                int groundTopY = findGroundTopY(pending.world(), pending.playerFeetPos().down());
                if (groundTopY == Integer.MIN_VALUE) continue;
                int blocksAboveGround = Math.max(0, pending.playerFeetY() - groundTopY);
                player.sendMessage(Text.literal(String.format(java.util.Locale.ROOT,
                    "[BlockChase] You were %d blocks above ground when you placed that block", blocksAboveGround)), false);
            }
        });
    }

    private static int findGroundTopY(ServerWorld world, BlockPos start) {
        for (int offset = 0; offset < 128; offset++) {
            BlockPos candidate = start.down(offset);
            if (candidate.getY() <= world.getBottomY()) break;
            BlockState state = world.getBlockState(candidate);
            if (!state.getCollisionShape(world, candidate).isEmpty()
                && state.isSolidBlock(world, candidate)) return candidate.getY() + 1;
        }
        return Integer.MIN_VALUE;
    }
}
