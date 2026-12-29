package com.jerinex.bot.mixin;

import com.jerinex.bot.bot.BotPlacedBlockTracker;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.command.argument.BlockStateArgument;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.command.SetBlockCommand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.function.Predicate;

@Mixin(SetBlockCommand.class)
abstract class SetBlockCommandMixin {
    @Inject(method = "execute", at = @At("HEAD"))
    private static void jerinexbot$beforeSetBlock(ServerCommandSource source, BlockPos pos,
            BlockStateArgument block, @Coerce Object mode, Predicate<?> condition, boolean strict,
            CallbackInfoReturnable<Integer> cir) {
        BotPlacedBlockTracker.beginCommandChange(source.getWorld(), List.of(pos));
    }

    @Inject(method = "execute", at = @At("RETURN"))
    private static void jerinexbot$afterSetBlock(ServerCommandSource source, BlockPos pos,
            BlockStateArgument block, @Coerce Object mode, Predicate<?> condition, boolean strict,
            CallbackInfoReturnable<Integer> cir) {
        BotPlacedBlockTracker.finishCommandChange(source.getWorld());
    }
}
