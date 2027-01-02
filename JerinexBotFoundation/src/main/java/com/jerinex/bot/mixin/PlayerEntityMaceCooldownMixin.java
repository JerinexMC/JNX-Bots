package com.jerinex.bot.mixin;

import com.jerinex.bot.bot.MaceController;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Applies the configured mace cooldown consistently to real players and JNX bots. */
@Mixin(PlayerEntity.class)
public abstract class PlayerEntityMaceCooldownMixin {
    @Unique private LivingEntity jerinex$maceTarget;
    @Unique private float jerinex$targetHealthBefore;
    @Unique private float jerinex$targetAbsorptionBefore;
    @Unique private boolean jerinex$trackingMaceHit;

    @Inject(method = "attack", at = @At("HEAD"), cancellable = true)
    private void jerinex$blockMaceAttackDuringCooldown(Entity target, CallbackInfo ci) {
        PlayerEntity player = (PlayerEntity) (Object) this;
        jerinex$trackingMaceHit = false;
        jerinex$maceTarget = null;
        if (player instanceof ServerPlayerEntity && player.getMainHandStack().isOf(Items.MACE)) {
            if (MaceController.isOnCooldown(player.getUuid())) {
                ci.cancel();
                return;
            }
            if (target instanceof LivingEntity livingTarget) {
                jerinex$maceTarget = livingTarget;
                jerinex$targetHealthBefore = livingTarget.getHealth();
                jerinex$targetAbsorptionBefore = livingTarget.getAbsorptionAmount();
                jerinex$trackingMaceHit = true;
            }
        }
    }

    @Inject(method = "attack", at = @At("RETURN"))
    private void jerinex$recordSuccessfulMaceAttack(Entity target, CallbackInfo ci) {
        PlayerEntity player = (PlayerEntity) (Object) this;
        if (player instanceof ServerPlayerEntity && jerinex$trackingMaceHit && jerinex$maceTarget != null
            && (jerinex$maceTarget.getHealth() < jerinex$targetHealthBefore
                || jerinex$maceTarget.getAbsorptionAmount() < jerinex$targetAbsorptionBefore)) {
            MaceController.recordAttack(player);
        }
        jerinex$trackingMaceHit = false;
        jerinex$maceTarget = null;
    }
}
