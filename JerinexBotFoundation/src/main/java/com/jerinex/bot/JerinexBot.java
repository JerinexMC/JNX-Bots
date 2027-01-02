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
            com.jerinex.bot.bot.NvNFunController.recordDamage(entity, source.getAttacker() instanceof LivingEntity living ? living : null, damageTaken);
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
            com.jerinex.bot.bot.NvNFunController.recordDeath(entity, damageSource.getAttacker() instanceof LivingEntity living ? living : null);
            if (entity instanceof ServerPlayerEntity player
                && player.getScoreboardTeam() != null
                && ("TeamPlayer".equals(player.getScoreboardTeam().getName())
                    || "TeamBot".equals(player.getScoreboardTeam().getName()))) {
                // Detach only the player who died. Keep both scoreboard teams and
                // their colors intact for every surviving teammate.
                try {
                    var server = ((ServerWorld) player.getEntityWorld()).getServer();
                    server.getCommandManager().getDispatcher().execute(
                        "team leave " + player.getName().getString(), server.getCommandSource());
                } catch (Exception ignored) { }
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> BotManager.removeAll());
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            MaceController.tickCooldownFeedback(server);
            BotManager.tick(server);
            AudienceController.tick(server);
            JumpController.tick(server);
            BotAiController.tick(server);
        });

        LOGGER.info("Jerinex Bot foundation loaded.");
    }
}
