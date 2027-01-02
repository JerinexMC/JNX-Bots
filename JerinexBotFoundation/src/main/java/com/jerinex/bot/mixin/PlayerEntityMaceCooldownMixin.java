package com.jerinex.bot.mixin;

import com.jerinex.bot.bot.MaceController;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Applies the configured mace cooldown consistently to real players and JNX bots. */
@Mixin(PlayerEntity.class)
public abstract class PlayerEntityMaceCooldownMixin {
    @Inject(method = "attack", at = @At("HEAD"), cancellable = true)
    private void jerinex$blockMaceAttackDuringCooldown(Entity target, CallbackInfo ci) {
        PlayerEntity player = (PlayerEntity) (Object) this;
        if (player instanceof ServerPlayerEntity
            && player.getMainHandStack().isOf(Items.MACE)
            && MaceController.isOnCooldown(player.getUuid())) {
            ci.cancel();
        }
    }

    @Inject(method = "attack", at = @At("RETURN"))
    private void jerinex$recordSuccessfulMaceAttack(Entity target, CallbackInfo ci) {
        PlayerEntity player = (PlayerEntity) (Object) this;
        if (player instanceof ServerPlayerEntity && player.getMainHandStack().isOf(Items.MACE)) {
            MaceController.recordAttack(player);
        }
    }
}
