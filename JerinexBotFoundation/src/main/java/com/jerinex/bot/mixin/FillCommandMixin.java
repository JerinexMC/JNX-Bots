package com.jerinex.bot.mixin;

import com.jerinex.bot.bot.BotPlacedBlockTracker;
import net.minecraft.command.argument.BlockStateArgument;
import net.minecraft.server.command.FillCommand;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.util.math.BlockBox;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

@Mixin(FillCommand.class)
abstract class FillCommandMixin {
    private static List<BlockPos> jerinexbot$positions(BlockBox box) {
        long volume = (long) (box.getMaxX() - box.getMinX() + 1)
            * (box.getMaxY() - box.getMinY() + 1)
            * (box.getMaxZ() - box.getMinZ() + 1);
        if (volume <= 0 || volume > 32768) return List.of();
        List<BlockPos> positions = new ArrayList<>((int) volume);
        for (int x = box.getMinX(); x <= box.getMaxX(); x++) {
            for (int y = box.getMinY(); y <= box.getMaxY(); y++) {
                for (int z = box.getMinZ(); z <= box.getMaxZ(); z++) {
                    positions.add(new BlockPos(x, y, z));
                }
            }
        }
        return positions;
    }

    @Inject(method = "execute", at = @At("HEAD"))
    private static void jerinexbot$beforeFill(ServerCommandSource source, BlockBox range,
            BlockStateArgument block, @Coerce Object mode, Predicate<?> filter, boolean strict,
            CallbackInfoReturnable<Integer> cir) {
        BotPlacedBlockTracker.beginCommandChange(source.getWorld(), jerinexbot$positions(range));
    }

    @Inject(method = "execute", at = @At("RETURN"))
    private static void jerinexbot$afterFill(ServerCommandSource source, BlockBox range,
            BlockStateArgument block, @Coerce Object mode, Predicate<?> filter, boolean strict,
            CallbackInfoReturnable<Integer> cir) {
        BotPlacedBlockTracker.finishCommandChange(source.getWorld());
    }
}
