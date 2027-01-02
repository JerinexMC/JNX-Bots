package com.jerinex.bot.bot;

import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** Pearl escape, offensive chase, and escape-pearl punish logic. */
public final class PearlPvpController {
    private static final Map<UUID, Brain> BRAINS = new HashMap<>();
    private static final Random RANDOM = new Random();
    private static final long PEARL_COOLDOWN_TICKS = 40L;

    private static final class Brain {
        long cooldownUntil;
        UUID observedPearl;
        long observedPearlTick;
        Vec3d observedPearlPosition = Vec3d.ZERO;
        Vec3d observedPearlVelocity = Vec3d.ZERO;
        boolean healing;
        boolean waitingForMeal;
        int mealsRemaining;
        int previousSlot = -1;
        int mealSlot = -1;
        boolean waitingForTeleport;
        Vec3d escapeOrigin = Vec3d.ZERO;
        long teleportWaitUntil;
        long mealWaitUntil;
        boolean jumpPending;
        long jumpTick;
    }

    private PearlPvpController() {}

    /** Escape toward a safe landing when Smart Mending needs to disengage. */
    public static boolean throwMendingEscapePearl(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || target == null || !target.isAlive()) return false;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuid(), ignored -> new Brain());
        if (tick < brain.cooldownUntil) return false;
        Vec3d landing = findEscapeLanding(bot, target);
        if (landing == null || !throwPearl(bot, landing, brain)) return false;
        brain.cooldownUntil = tick + PEARL_COOLDOWN_TICKS;
        brain.healing = false;
        brain.waitingForTeleport = false;
        brain.previousSlot = -1;
        return true;
    }

    /** Cancel pearl/healing ownership when a trapped opponent becomes a guaranteed combat target. */
    public static void cancelForTrappedTarget(ServerPlayerEntity bot) {
        if (bot == null) return;
        Brain brain = BRAINS.get(bot.getUuid());
        if (brain == null) return;
        if (bot.isUsingItem() && !bot.getActiveItem().isEmpty() && isFoodId(
            Registries.ITEM.getId(bot.getActiveItem().getItem()).getPath())) bot.clearActiveItem();
        if (brain.mealSlot >= 9 && brain.mealSlot < bot.getInventory().size()) {
            bot.getInventory().swapSlotWithHotbar(brain.mealSlot);
        }
        if (brain.previousSlot >= 0) bot.getInventory().setSelectedSlot(brain.previousSlot);
        brain.healing = false;
        brain.waitingForMeal = false;
        brain.waitingForTeleport = false;
        brain.mealsRemaining = 0;
        brain.mealSlot = -1;
        brain.previousSlot = -1;
        brain.jumpPending = false;
        brain.observedPearl = null;
    }

    /** Emergency escape is available to every difficulty; advanced chase reactions are not. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, long tick) {
        if (bot == null || !bot.isAlive()) return false;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuid(), ignored -> new Brain());

        if (brain.healing) return tickHealing(bot, brain, tick);

        // Execute the crit jump about five ticks before the estimated pearl arrival.
        if (brain.jumpPending && tick >= brain.jumpTick) {
            if (bot.isOnGround()) bot.jump();
            brain.jumpPending = false;
        }

        if (target == null || !target.isAlive() || bot.isTeammate(target)) {
            brain.observedPearl = null;
            return false;
        }

        double distance = Math.sqrt(bot.squaredDistanceTo(target));
        String difficulty = BotManager.difficulty(bot.getName().getString());

        // Emergency: <=3 hearts, enemy within 3 blocks, and enemy has >=2 hearts more.
        if (bot.getHealth() <= 6.0f && distance <= 3.0
            && target.getHealth() >= bot.getHealth() + 4.0f
            && tick >= brain.cooldownUntil && findSlot(bot, Items.ENDER_PEARL) >= 0) {
            Vec3d destination = findEscapeLanding(bot, target);
            if (destination != null && throwPearl(bot, destination, brain)) {
                brain.cooldownUntil = tick + PEARL_COOLDOWN_TICKS;
                brain.healing = true;
                brain.mealsRemaining = chooseMeals(bot, destination.distanceTo(
                    new Vec3d(target.getX(), target.getY(), target.getZ())));
                brain.waitingForMeal = false;
                brain.waitingForTeleport = true;
                brain.escapeOrigin = new Vec3d(bot.getX(), bot.getY(), bot.getZ());
                brain.teleportWaitUntil = tick + 30L;
                return true;
            }
        }

        // Easy and default bots never use the advanced offensive pearl reactions.
        if (!difficulty.equals("medium") && !difficulty.equals("hard")) return false;

        // Chase an opponent who is eating at <=4 hearts, has more health, and is >=4 blocks away.
        if (distance >= 4.0 && target.getHealth() <= 8.0f
            && target.getHealth() > bot.getHealth() && isEating(target)
            && tick >= brain.cooldownUntil && findSlot(bot, Items.ENDER_PEARL) >= 0) {
            Vec3d predicted = new Vec3d(target.getX(), target.getY(), target.getZ()).add(target.getVelocity().multiply(4.0))
                .add(0.0, 1.0, 0.0);
            if (throwPearl(bot, predicted, brain, -4.0f)) {
                brain.cooldownUntil = tick + PEARL_COOLDOWN_TICKS;
                brain.previousSlot = -1;
                scheduleCritJump(brain, distance, tick);
                return false;
            }
        }

        // Detect a target's escape pearl while it is still close enough to intercept.
        if (target.getHealth() <= 10.0f && bot.getHealth() >= target.getHealth() + 4.0f
            && (distance <= 5.0 || brain.observedPearl != null) && tick >= brain.cooldownUntil) {
            Entity observed = brain.observedPearl == null ? null : bot.getEntityWorld().getEntity(brain.observedPearl);
            EnderPearlEntity escapePearl = observed instanceof EnderPearlEntity pearl && pearl.isAlive()
                && pearl.getOwner() == target ? pearl : findTargetPearl(bot, target);
            if (escapePearl != null) {
                if (!escapePearl.getUuid().equals(brain.observedPearl)) {
                    brain.observedPearl = escapePearl.getUuid();
                    brain.observedPearlTick = tick;
                }
                brain.observedPearlPosition = new Vec3d(escapePearl.getX(), escapePearl.getY(), escapePearl.getZ());
                brain.observedPearlVelocity = escapePearl.getVelocity();
            }
            if (brain.observedPearl != null && tick - brain.observedPearlTick <= 40L) {
                long reaction = difficulty.equals("hard")
                    ? (RANDOM.nextFloat() < 0.35f ? 5L : 10L) : 20L;
                if (tick - brain.observedPearlTick >= reaction
                    && brain.observedPearlVelocity.lengthSquared() > 0.001) {
                    Vec3d predictedLanding = brain.observedPearlPosition
                        .add(brain.observedPearlVelocity.multiply(8.0)).add(0.0, -2.0, 0.0);
                    if (throwPearl(bot, predictedLanding, brain, -4.0f)) {
                        brain.cooldownUntil = tick + PEARL_COOLDOWN_TICKS;
                        brain.previousSlot = -1;
                        scheduleCritJump(brain, Math.sqrt(bot.squaredDistanceTo(predictedLanding)), tick);
                        brain.observedPearl = null;
                        return false;
                    }
                }
            } else {
                brain.observedPearl = null;
            }
        } else {
            brain.observedPearl = null;
        }
        return false;
    }

    private static boolean tickHealing(ServerPlayerEntity bot, Brain brain, long tick) {
        if (brain.waitingForTeleport) {
            if (bot.squaredDistanceTo(brain.escapeOrigin) < 9.0 && tick < brain.teleportWaitUntil) return true;
            brain.waitingForTeleport = false;
        }
        if (brain.waitingForMeal) {
            if (bot.isUsingItem() && tick < brain.mealWaitUntil) return true;
            if (bot.isUsingItem()) bot.clearActiveItem();
            brain.waitingForMeal = false;
            if (brain.mealSlot >= 9) bot.getInventory().swapSlotWithHotbar(brain.mealSlot);
            brain.mealSlot = -1;
            brain.mealsRemaining--;
            if (bot.getHungerManager().getFoodLevel() >= 19
                && bot.getHungerManager().getSaturationLevel() >= 8.0f) brain.mealsRemaining = 0;
        }
        if (brain.mealsRemaining > 0) {
            int food = findFoodSlot(bot);
            if (food >= 0) {
                if (brain.previousSlot < 0) brain.previousSlot = bot.getInventory().getSelectedSlot();
                brain.mealSlot = selectSlot(bot, food);
                var result = bot.interactionManager.interactItem(
                    bot, bot.getEntityWorld(), bot.getMainHandStack(), Hand.MAIN_HAND);
                if (result.isAccepted()) {
                    brain.waitingForMeal = true;
                    brain.mealWaitUntil = tick + 50L;
                    return true;
                }
                if (brain.mealSlot >= 9) bot.getInventory().swapSlotWithHotbar(brain.mealSlot);
                brain.mealSlot = -1;
            }
            brain.mealsRemaining = 0;
        }
        if (brain.previousSlot >= 0) bot.getInventory().setSelectedSlot(brain.previousSlot);
        brain.previousSlot = -1;
        brain.healing = false;
        return false;
    }

    private static int chooseMeals(ServerPlayerEntity bot, double oldDistance) {
        if (bot.getHungerManager().getFoodLevel() >= 19
            && bot.getHungerManager().getSaturationLevel() >= 8.0f) return 1;
        if (oldDistance < 10.0) return 1;
        if (oldDistance < 14.0) return 2;
        return 3;
    }

    private static boolean isEating(LivingEntity entity) {
        return entity.isUsingItem() && !entity.getActiveItem().isEmpty()
            && isFoodId(Registries.ITEM.getId(entity.getActiveItem().getItem()).getPath());
    }

    private static Vec3d findEscapeLanding(ServerPlayerEntity bot, LivingEntity target) {
        World world = bot.getEntityWorld();
        Vec3d away = new Vec3d(bot.getX() - target.getX(), 0.0, bot.getZ() - target.getZ());
        if (away.lengthSquared() < 0.001) away = new Vec3d(-Math.sin(Math.toRadians(bot.getYaw())), 0.0,
            Math.cos(Math.toRadians(bot.getYaw())));
        away = away.normalize();

        Vec3d best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int distance = 7; distance <= 16; distance++) {
            Vec3d center = new Vec3d(target.getX(), target.getY(), target.getZ()).add(away.multiply(distance));
            BlockPos base = BlockPos.ofFloored(center);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dy = -2; dy <= 2; dy++) {
                        BlockPos feet = base.add(dx, dy, dz);
                        BlockPos floor = feet.down();
                        BlockState floorState = world.getBlockState(floor);
                        if (!floorState.isSolidBlock(world, floor) || !world.getFluidState(floor).isEmpty()
                            || !world.getBlockState(feet).isAir() || !world.getBlockState(feet.up()).isAir()
                            || !world.getFluidState(feet).isEmpty() || !world.getFluidState(feet.up()).isEmpty()) continue;
                        Vec3d candidate = new Vec3d(feet.getX() + 0.5, feet.getY() + 1.0, feet.getZ() + 0.5);
                        double fromTarget = candidate.squaredDistanceTo(new Vec3d(target.getX(), target.getY(), target.getZ()));
                        if (fromTarget < 36.0) continue;
                        double score = candidate.squaredDistanceTo(center);
                        if (score < bestDistance) {
                            bestDistance = score;
                            best = candidate;
                        }
                    }
                }
            }
            if (best != null) break;
        }
        return best;
    }

    private static EnderPearlEntity findTargetPearl(ServerPlayerEntity bot, LivingEntity target) {
        Box search = bot.getBoundingBox().expand(5.0);
        return bot.getEntityWorld().getEntitiesByClass(EnderPearlEntity.class, search,
            pearl -> pearl.isAlive() && pearl.getOwner() == target).stream()
            .filter(pearl -> {
                Vec3d away = new Vec3d(target.getX() - bot.getX(), 0.0, target.getZ() - bot.getZ());
                Vec3d velocity = new Vec3d(pearl.getVelocity().x, 0.0, pearl.getVelocity().z);
                return velocity.lengthSquared() > 0.001 && velocity.dotProduct(away) > 0.0;
            }).findFirst().orElse(null);
    }

    private static void scheduleCritJump(Brain brain, double distance, long tick) {
        long estimatedFlight = Math.max(6L, Math.min(30L, (long) Math.ceil(distance / 1.45)));
        brain.jumpTick = tick + Math.max(1L, estimatedFlight - 5L);
        brain.jumpPending = true;
    }

    private static boolean throwPearl(ServerPlayerEntity bot, Vec3d destination, Brain brain) {
        return throwPearl(bot, destination, brain, 0.0f);
    }

    private static boolean throwPearl(ServerPlayerEntity bot, Vec3d destination, Brain brain, float pitchOffset) {
        int pearlSlot = findSlot(bot, Items.ENDER_PEARL);
        if (pearlSlot < 0) return false;
        int previous = bot.getInventory().getSelectedSlot();
        if (brain.previousSlot < 0) brain.previousSlot = previous;
        boolean swapped = pearlSlot >= 9;
        selectSlot(bot, pearlSlot);
        Vec3d aim = destination.subtract(bot.getEyePos());
        if (aim.lengthSquared() < 0.001) {
            bot.getInventory().setSelectedSlot(previous);
            return false;
        }
        face(bot, destination, pitchOffset);
        var result = bot.interactionManager.interactItem(
            bot, bot.getEntityWorld(), bot.getMainHandStack(), Hand.MAIN_HAND);
        bot.getInventory().setSelectedSlot(previous);
        if (swapped) bot.getInventory().swapSlotWithHotbar(pearlSlot);
        return result.isAccepted();
    }

    private static void face(ServerPlayerEntity bot, Vec3d point, float pitchOffset) {
        double dx = point.x - bot.getX();
        double dy = point.y - bot.getEyeY();
        double dz = point.z - bot.getZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (MathHelper.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float) (-MathHelper.atan2(dy, horizontal) * 180.0 / Math.PI) + pitchOffset;
        bot.setYaw(yaw);
        bot.setHeadYaw(yaw);
        bot.setPitch(pitch);
    }

    private static int findFoodSlot(ServerPlayerEntity bot) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (!stack.isEmpty() && isFoodId(Registries.ITEM.getId(stack.getItem()).getPath())) return i;
        }
        return -1;
    }

    private static int findSlot(ServerPlayerEntity bot, net.minecraft.item.Item item) {
        for (int i = 0; i < Math.min(36, bot.getInventory().size()); i++) {
            if (bot.getInventory().getStack(i).isOf(item)) return i;
        }
        return -1;
    }

    private static int selectSlot(ServerPlayerEntity bot, int slot) {
        if (slot < 0 || slot >= bot.getInventory().size()) return -1;
        if (slot >= 9) {
            bot.getInventory().swapSlotWithHotbar(slot);
            return slot;
        }
        bot.getInventory().setSelectedSlot(slot);
        return -1;
    }

    private static boolean isFoodId(String id) {
        return id.contains("apple") || id.contains("bread") || id.contains("beef")
            || id.contains("porkchop") || id.contains("chicken") || id.contains("mutton")
            || id.contains("rabbit") || id.contains("fish") || id.contains("potato")
            || id.contains("carrot") || id.contains("stew") || id.contains("cookie")
            || id.contains("melon") || id.contains("chorus_fruit") || id.contains("beetroot")
            || id.contains("pie") || id.contains("berries") || id.contains("kelp")
            || id.contains("honey_bottle") || id.contains("rotten_flesh") || id.contains("spider_eye");
    }
}
