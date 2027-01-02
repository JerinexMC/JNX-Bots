package com.jerinex.bot;

import com.jerinex.bot.bot.BotManager;
import com.jerinex.bot.bot.AudienceController;
import com.jerinex.bot.bot.BotPlacedBlockTracker;
import com.jerinex.bot.bot.MaceController;
import com.jerinex.bot.bot.MaceThreatController;
import net.minecraft.item.Items;
import net.minecraft.item.BlockItem;
import net.minecraft.util.math.BlockPos;
import com.jerinex.bot.bot.BotAiController;
import com.jerinex.bot.command.BotCommands;
import com.jerinex.bot.command.BotSpawnCommands;
import com.jerinex.bot.config.BotConfig;
import com.jerinex.bot.config.CobwebConfig;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.minecraft.entity.projectile.WindChargeEntity;
import com.jerinex.bot.bot.IncomingWindchargeController;
import com.jerinex.bot.bot.AdvancedChaseController;
import com.jerinex.bot.bot.JumpController;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.util.ActionResult;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.entity.LivingEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class JerinexBot implements ModInitializer {
    public static final String MOD_ID = "jerinexbot";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        BotConfig.load();
        CobwebConfig.load();

        CommandRegistrationCallback.EVENT.register(
            (dispatcher, registryAccess, environment) ->
                BotCommands.register(dispatcher)
        );

        // Enforce mace cooldown on the actual attack event. The visual item cooldown alone
        // does not prevent melee damage; FAIL cancels the attempted hit server-side.
        AttackEntityCallback.EVENT.register((player, world, hand, target, hitResult) -> {
            if (!world.isClient() && player.getStackInHand(hand).isOf(Items.MACE)) {
                if (MaceController.isOnCooldown(player.getUuid())
                    || player.getItemCooldownManager().isCoolingDown(Items.MACE.getDefaultStack())) {
                    return ActionResult.FAIL;
                }
                MaceController.recordAttack(player);
            }
            return ActionResult.PASS;
        });

        // Track actual player block-placement positions without treating ordinary clicks
        // as placements. Both clicked and adjacent positions are candidates because
        // replaceable blocks can be placed into the clicked position.
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!world.isClient() && player.getStackInHand(hand).getItem() instanceof BlockItem) {
                BlockPos clicked = hitResult.getBlockPos();
                BotPlacedBlockTracker.recordPlayerPlacement(world, clicked);
                BotPlacedBlockTracker.recordPlayerPlacement(world, clicked.offset(hitResult.getSide()));
            }
            return ActionResult.PASS;
        });

        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamage, damageTaken, blocked) -> {
            if (source.getAttacker() instanceof LivingEntity attacker
                && attacker.getMainHandStack().isOf(Items.MACE)) {
                MaceController.recordAttack(attacker);
            }
            if (entity instanceof ServerPlayerEntity bot
                && BotManager.get(bot.getName().getString()) != null
                && source.getAttacker() instanceof LivingEntity attacker) {
                BotAiController.recordDamage(bot, attacker, blocked);
            }
            if (entity instanceof ServerPlayerEntity victim && source.getAttacker() instanceof LivingEntity attacker) {
                AudienceController.onCombat(victim, attacker);
            }
        });
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (entity instanceof WindChargeEntity windCharge) {
                IncomingWindchargeController.onWindChargeLaunched(windCharge);
                AdvancedChaseController.onWindChargeLaunched(windCharge, BotAiController.currentTick());
                MaceThreatController.onWindChargeLaunched(windCharge);
            }
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, damageSource) -> {
            if (entity instanceof ServerPlayerEntity player
                && BotManager.get(player.getName().getString()) == null
                && player.getScoreboardTeam() != null
                && ("TeamPlayer".equals(player.getScoreboardTeam().getName())
                    || "TeamBot".equals(player.getScoreboardTeam().getName()))) {
                BotSpawnCommands.clearTeamColors(((ServerWorld) player.getEntityWorld()).getServer());
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> BotManager.removeAll());
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            BotManager.tick(server);
            AudienceController.tick(server);
            JumpController.tick(server);
            BotAiController.tick(server);
        });

        LOGGER.info("Jerinex Bot foundation loaded.");
    }
}
