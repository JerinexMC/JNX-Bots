package com.jerinex.bot.mixin;

import com.jerinex.bot.config.PvpServerMode;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.Items;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Enforces the five-tick shield raise warmup for players and bots when enabled. */
@Mixin(LivingEntity.class)
public abstract class PlayerEntityShieldDelayMixin {
    @Inject(method = "isBlocking", at = @At("HEAD"), cancellable = true)
    private void jerinex$enforceShieldWarmup(CallbackInfoReturnable<Boolean> cir) {
        if (!PvpServerMode.isEnabled()) return;
        LivingEntity entity = (LivingEntity) (Object) this;
        if (entity.isUsingItem() && entity.getActiveItem().isOf(Items.SHIELD)
            && entity.getItemUseTime() < 5) cir.setReturnValue(false);
    }
}
