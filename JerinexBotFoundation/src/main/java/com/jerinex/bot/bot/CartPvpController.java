package com.jerinex.bot.bot;

import net.minecraft.block.Blocks;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.vehicle.TntMinecartEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import com.jerinex.bot.config.BotConfig;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Tick-driven rail, TNT-minecart, flame-bow cart PvP sequence. */
public final class CartPvpController {
    private static final Map<UUID, Sequence> ACTIVE = new HashMap<>();
    private static final Map<UUID, Long> COOLDOWNS = new HashMap<>();

    private static final class Sequence {
        int phase;
        UUID targetId;
        BlockPos groundPos;
        BlockPos railPos;
        UUID cartId;
        long startedTick;
        long bowStartedTick;
        long bowReleasedTick;
        int previousSlot;
        float previousYaw;
        float previousPitch;
        final List<Integer> swappedMainInventorySlots = new ArrayList<>();
    }

    private CartPvpController() {}

    public static boolean tick(ServerPlayerEntity bot, LivingEntity preferredTarget, long tick) {
        if (bot == null || !bot.isAlive()) return false;
        UUID id = bot.getUuid();
        Sequence sequence = ACTIVE.get(id);
        if (sequence != null) {
            Entity tracked = sequence.targetId == null ? null : bot.getEntityWorld().getEntity(sequence.targetId);
            if (!(tracked instanceof LivingEntity target) || !target.isAlive()) {
                finish(bot, sequence);
                return false;
            }
            return advance(bot, target, sequence, tick);
        }

        if (COOLDOWNS.getOrDefault(id, 0L) > System.currentTimeMillis()) return false;
        if (preferredTarget == null || !preferredTarget.isAlive() || bot.isTeammate(preferredTarget)) return false;

        double distance = Math.sqrt(bot.squaredDistanceTo(preferredTarget));
        boolean targetWebbed = isCobwebbed(preferredTarget);
        boolean lowHealthNear = preferredTarget.getHealth() <= 10.0f && distance <= 8.0;
        boolean webbedChance = targetWebbed && distance <= 10.0 && bot.getRandom().nextFloat() < 0.25f;
        if (!lowHealthNear && !webbedChance) return false;

        int railSlot = findSlot(bot, Items.RAIL, false);
        int cartSlot = findSlot(bot, Items.TNT_MINECART, false);
        int bowSlot = findSlot(bot, Items.BOW, true);
        int arrowSlot = findSlot(bot, Items.ARROW, false);
        if (railSlot < 0 || cartSlot < 0 || bowSlot < 0 || arrowSlot < 0) return false;

        BlockPos ground = findTargetGround(bot, preferredTarget);
        if (ground == null) return false;
        BlockPos rail = ground.up();
        Vec3d railAim = new Vec3d(ground.getX() + 0.5, ground.getY() + 1.0, ground.getZ() + 0.5);
        if (bot.getEyePos().distanceTo(railAim) > 4.5) return false;
        // Keep the bot at least three blocks from the blast location.
        if (new Vec3d(bot.getX(), bot.getY(), bot.getZ()).squaredDistanceTo(Vec3d.ofCenter(rail)) < 9.0) return false;
        if (!bot.getEntityWorld().getBlockState(rail).isAir()) return false;

        Sequence next = new Sequence();
        next.phase = 1;
        next.targetId = preferredTarget.getUuid();
        next.groundPos = ground;
        next.railPos = rail;
        next.startedTick = tick;
        next.previousSlot = bot.getInventory().getSelectedSlot();
        next.previousYaw = bot.getYaw();
        next.previousPitch = bot.getPitch();
        ACTIVE.put(id, next);

        if (!equip(bot, railSlot, next)) {
            finish(bot, next);
            return false;
        }
        face(bot, railAim);
        BlockHitResult railHit = new BlockHitResult(railAim, Direction.UP, ground, false);
        var railResult = bot.interactionManager.interactBlock(
            bot, bot.getEntityWorld(), bot.getMainHandStack(), Hand.MAIN_HAND, railHit);
        if (!railResult.isAccepted() && !bot.getEntityWorld().getBlockState(rail).isOf(Blocks.RAIL)) {
            finish(bot, next);
            return false;
        }
        return true;
    }

    private static boolean advance(ServerPlayerEntity bot, LivingEntity target, Sequence sequence, long tick) {
        World world = bot.getEntityWorld();
        if (sequence.phase == 1) {
            if (tick <= sequence.startedTick) return true;
            if (!world.getBlockState(sequence.railPos).isOf(Blocks.RAIL)) {
                finish(bot, sequence);
                return false;
            }
            int cartSlot = findSlot(bot, Items.TNT_MINECART, false);
            if (cartSlot < 0 || !equip(bot, cartSlot, sequence)) {
                finish(bot, sequence);
                return false;
            }
            Vec3d cartAim = new Vec3d(sequence.railPos.getX() + 0.5,
                sequence.railPos.getY() + 0.0625, sequence.railPos.getZ() + 0.5);
            face(bot, cartAim);
            BlockHitResult cartHit = new BlockHitResult(cartAim, Direction.UP, sequence.railPos, false);
            var cartResult = bot.interactionManager.interactBlock(
                bot, world, bot.getMainHandStack(), Hand.MAIN_HAND, cartHit);
            if (!cartResult.isAccepted()) {
                finish(bot, sequence);
                return false;
            }
            sequence.phase = 2;
            sequence.startedTick = tick;
            COOLDOWNS.put(bot.getUuid(), System.currentTimeMillis() + BotConfig.get().cartCooldownSeconds * 1000L);
            return true;
        }

        if (sequence.phase == 2) {
            TntMinecartEntity cart = findCart(world, sequence.railPos);
            if (cart == null) {
                if (tick - sequence.startedTick > 2) {
                    finish(bot, sequence);
                    return false;
                }
                return true;
            }
            sequence.cartId = cart.getUuid();
            int bowSlot = findSlot(bot, Items.BOW, true);
            if (bowSlot < 0 || !equip(bot, bowSlot, sequence)) {
                finish(bot, sequence);
                return false;
            }
            face(bot, new Vec3d(cart.getX(), cart.getY() + 0.35, cart.getZ()));
            var bowResult = bot.interactionManager.interactItem(
                bot, world, bot.getMainHandStack(), Hand.MAIN_HAND);
            if (!bowResult.isAccepted()) {
                finish(bot, sequence);
                return false;
            }
            sequence.phase = 3;
            sequence.bowStartedTick = tick;
            return true;
        }

        if (sequence.phase == 3) {
            TntMinecartEntity cart = sequence.cartId == null ? null : findCartById(world, sequence.cartId);
            if (cart == null) {
                if (bot.isUsingItem()) bot.stopUsingItem();
                finish(bot, sequence);
                return false;
            }
            face(bot, new Vec3d(cart.getX(), cart.getY() + 0.35, cart.getZ()));
            Vec3d away = new Vec3d(bot.getX() - cart.getX(), 0.0, bot.getZ() - cart.getZ());
            if (away.lengthSquared() > 1.0E-5) {
                away = away.normalize().multiply(0.12);
                bot.setVelocity(away.x, bot.getVelocity().y, away.z);
            }
            bot.forwardSpeed = 0.0f;
            bot.sidewaysSpeed = 0.0f;
            if (tick - sequence.bowStartedTick >= 5) {
                bot.stopUsingItem();
                sequence.phase = 4;
                sequence.bowReleasedTick = tick;
            }
            return true;
        }

        if (sequence.phase == 4) {
            // Give the arrow a few ticks to connect; if the opponent is launched,
            // normal combat resumes immediately for the follow-up.
            if (!target.isOnGround() && target.getVelocity().y > 0.12) {
                finish(bot, sequence);
                return false;
            }
            if (tick - sequence.bowReleasedTick >= 6) {
                finish(bot, sequence);
                return false;
            }
            return true;
        }
        finish(bot, sequence);
        return false;
    }

    private static BlockPos findTargetGround(ServerPlayerEntity bot, LivingEntity target) {
        Vec3d predicted = new Vec3d(target.getX(), target.getY(), target.getZ()).add(target.getVelocity().multiply(2.0));
        World world = bot.getEntityWorld();
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        int baseX = MathHelper.floor(predicted.x);
        int baseY = MathHelper.floor(predicted.y);
        int baseZ = MathHelper.floor(predicted.z);
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                for (int down = 1; down <= 3; down++) {
                    BlockPos ground = new BlockPos(baseX + x, baseY - down, baseZ + z);
                    BlockPos rail = ground.up();
                    if (!world.getBlockState(ground).isSolidBlock(world, ground)
                        || !world.getBlockState(rail).isAir()
                        || !Blocks.RAIL.getDefaultState().canPlaceAt(world, rail)) continue;
                    double distance = Vec3d.ofCenter(ground).squaredDistanceTo(predicted);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = ground.toImmutable();
                    }
                }
            }
        }
        return best;
    }

    private static TntMinecartEntity findCart(World world, BlockPos railPos) {
        return world.getEntitiesByClass(TntMinecartEntity.class, new Box(railPos).expand(1.0),
            Entity::isAlive).stream().findFirst().orElse(null);
    }

    private static TntMinecartEntity findCartById(World world, UUID id) {
        Entity entity = world.getEntity(id);
        return entity instanceof TntMinecartEntity cart && cart.isAlive() ? cart : null;
    }

    private static int findSlot(ServerPlayerEntity bot, net.minecraft.item.Item item, boolean flameBow) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (!stack.isOf(item)) continue;
            if (flameBow) {
                Object enchantments = stack.get(DataComponentTypes.ENCHANTMENTS);
                if (enchantments == null || !enchantments.toString().toLowerCase(java.util.Locale.ROOT).contains("flame")) continue;
            }
            return i;
        }
        return -1;
    }

    private static boolean equip(ServerPlayerEntity bot, int slot, Sequence sequence) {
        var inventory = bot.getInventory();
        if (slot < 0 || slot >= inventory.size()) return false;
        if (slot >= 9) {
            inventory.setSelectedSlot(sequence.previousSlot);
            inventory.swapSlotWithHotbar(slot);
            sequence.swappedMainInventorySlots.add(slot);
            inventory.setSelectedSlot(sequence.previousSlot);
        } else {
            inventory.setSelectedSlot(slot);
        }
        return true;
    }

    private static boolean isCobwebbed(LivingEntity target) {
        BlockPos feet = target.getBlockPos();
        World world = target.getEntityWorld();
        return world.getBlockState(feet).isOf(Blocks.COBWEB)
            || world.getBlockState(feet.up()).isOf(Blocks.COBWEB)
            || world.getBlockState(BlockPos.ofFloored(target.getEyePos())).isOf(Blocks.COBWEB);
    }

    private static void face(ServerPlayerEntity bot, Vec3d point) {
        Vec3d from = bot.getEyePos();
        double dx = point.x - from.x;
        double dy = point.y - from.y;
        double dz = point.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        bot.setYaw(MathHelper.wrapDegrees(yaw));
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
    }

    private static void finish(ServerPlayerEntity bot, Sequence sequence) {
        if (bot.isUsingItem() && bot.getActiveItem().isOf(Items.BOW)) bot.clearActiveItem();
        var inventory = bot.getInventory();
        for (int i = sequence.swappedMainInventorySlots.size() - 1; i >= 0; i--) {
            int slot = sequence.swappedMainInventorySlots.get(i);
            if (slot >= 9 && slot < inventory.size()) {
                inventory.setSelectedSlot(sequence.previousSlot);
                inventory.swapSlotWithHotbar(slot);
            }
        }
        inventory.setSelectedSlot(sequence.previousSlot);
        bot.setYaw(sequence.previousYaw);
        bot.setHeadYaw(sequence.previousYaw);
        bot.setPitch(sequence.previousPitch);
        bot.forwardSpeed = 0.0f;
        bot.sidewaysSpeed = 0.0f;
        ACTIVE.remove(bot.getUuid());
    }

    public static void reset(ServerPlayerEntity bot) {
        if (bot == null) return;
        Sequence sequence = ACTIVE.get(bot.getUuid());
        if (sequence != null) finish(bot, sequence);
    }
}
