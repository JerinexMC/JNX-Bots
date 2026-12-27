package com.jerinex.bot.bot;

import com.jerinex.bot.config.CobwebConfig;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Server-side cobweb placement brain. All placement is support-checked,
 * range-limited, target-specific, and delayed by one tick after selecting the web.
 */
public final class CobwebController {
    private static final Random RANDOM = new Random();
    private static final Map<String, Brain> BRAINS = new HashMap<>();

    private static final class Brain {
        UUID target;
        long lastTargetEatTick = -1000;
        long lastStunWebTick = -1000;
        long lastPredictTick = -1000;
        long lastBubbleTick = -1000;
        long lastHitWebTick = -1000;
        float lastTargetHealth;
        boolean targetWasBlocking;
        boolean targetWasEating;
        long targetFinishedEatingTick = -1;
        int targetShieldDropTicks = -1;
        Pending pending;
        int waterReactionTicks = -1;
        BlockPos waterPos;
        int waterReturnTicks;
        long waterPlacedTick = -1;
        int waterSlot = -1;
        int waterPreviousSlot = -1;
        long waterCooldownUntil;
        long nextWebCheckTick;
        int pressurePlateReactionTicks = -1;
        int successfulHitsSinceHitweb;
        int nextHitWebAt = nextHitWebThreshold();
        int hitsWhileWebbed;
        int waterHitThreshold = 3 + RANDOM.nextInt(3);
    }

    private record Pending(BlockPos pos, int hotbarSlot, int previousSlot, long placeAtTick) {}

    private CobwebController() {}

    /** Track hits received while this individual bot is trapped in a cobweb. */
    public static void recordDamage(ServerPlayerEntity bot) {
        if (bot == null || !bot.isAlive()) return;
        String key = bot.getUuidAsString();
        Brain brain = BRAINS.computeIfAbsent(key, ignored -> new Brain());
        World world = bot.getEntityWorld();
        boolean webbed = world.getBlockState(bot.getBlockPos()).isOf(Blocks.COBWEB)
            || world.getBlockState(bot.getBlockPos().up()).isOf(Blocks.COBWEB)
            || world.getBlockState(BlockPos.ofFloored(bot.getEyePos())).isOf(Blocks.COBWEB);
        if (!webbed) return;
        brain.hitsWhileWebbed++;
        if (bot.getHealth() <= 8.0f) {
            brain.waterReactionTicks = 6;
        } else if (brain.hitsWhileWebbed >= brain.waterHitThreshold) {
            brain.waterReactionTicks = 6;
        }
    }

    /** @return true only while the bot is committing its one-tick cobweb hotbar/place action. */
    public static boolean tick(ServerPlayerEntity bot, LivingEntity target, String difficulty, long tick) {
        if (bot == null || target == null || !bot.isAlive() || !target.isAlive() || bot.isTeammate(target)) return false;
        String key = bot.getUuidAsString();
        Brain brain = BRAINS.computeIfAbsent(key, ignored -> new Brain());
        if (!target.getUuid().equals(brain.target)) {
            brain.target = target.getUuid();
            brain.lastTargetHealth = target.getHealth();
            brain.targetWasBlocking = target.isBlocking();
            brain.targetShieldDropTicks = -1;
            brain.pending = null;
            brain.successfulHitsSinceHitweb = 0;
            brain.nextHitWebAt = nextHitWebThreshold();
        }

        PlayerInventory inventory = bot.getInventory();
        if (brain.pending != null) {
            Pending pending = brain.pending;
            if (tick < pending.placeAtTick()) {
                inventory.setSelectedSlot(pending.hotbarSlot());
                return true;
            }
            inventory.setSelectedSlot(pending.hotbarSlot());
            World world = bot.getEntityWorld();
            if (isSafePlacement(world, pending.pos())) {
                world.setBlockState(pending.pos(), Blocks.COBWEB.getDefaultState());
                ItemStack web = inventory.getStack(pending.hotbarSlot());
                if (!web.isEmpty() && Registries.ITEM.getId(web.getItem()).getPath().equals("cobweb")) web.decrement(1);
                world.playSound(null, pending.pos(), SoundEvents.BLOCK_COBWEB_PLACE, SoundCategory.BLOCKS, 0.9f, 0.92f + RANDOM.nextFloat() * 0.16f);
            }
            inventory.setSelectedSlot(pending.previousSlot());
            brain.pending = null;
            return true;
        }

        if (isWebbedHead(bot)) return false;
        double distance = Math.sqrt(bot.squaredDistanceTo(target));
        if (distance > 3.5) return false;

        CobwebConfig.Profile profile = CobwebConfig.forDifficulty(difficulty);
        // Sword-kit utility pressure is only allowed once the opponent's shield is
        // genuinely unavailable: broken/absent, or currently disabled by cooldown.
        if (isSwordKit(bot) && hasUsableOpponentShield(target)) return false;
        if (profile.pressurePlateWebbing && handlePressurePlateWebbing(target, tick, brain)) return true;
        if (!bot.canSee(target)) return false;
        int webCount = countCobwebs(bot);
        boolean reducedWebReserve = (difficulty.equals("medium") || difficulty.equals("hard")) && webCount <= 20;
        BlockPos targetFeet = target.getBlockPos();
        boolean targetEating = target.isUsingItem() && isFood(target.getActiveItem());
        if (targetEating) brain.lastTargetEatTick = tick;
        if (brain.targetWasEating && !targetEating) brain.targetFinishedEatingTick = tick;
        brain.targetWasEating = targetEating;

        // Queue a feet web shortly after the opponent finishes eating, then resume normal combat.
        if (!targetEating && brain.targetFinishedEatingTick >= 0
            && tick - brain.targetFinishedEatingTick <= 8
            && tryQueue(bot, target, targetFeet, tick, brain, false)) {
            brain.targetFinishedEatingTick = -1;
            brain.lastTargetEatTick = -1000;
            return true;
        }
        if (brain.targetFinishedEatingTick >= 0 && tick - brain.targetFinishedEatingTick > 8) {
            brain.targetFinishedEatingTick = -1;
        }

        boolean targetBlocking = target.isBlocking();
        if (brain.targetWasBlocking && !targetBlocking) brain.targetShieldDropTicks = 0;
        else if (brain.targetShieldDropTicks >= 0) brain.targetShieldDropTicks++;
        brain.targetWasBlocking = targetBlocking;

        BlockPos behind = behindTarget(target);
        BlockPos head = targetFeet.up();

        // Hitweb is paced by successful hits: choose 6, 8, or 10 each cycle.
        // If the configured chance fails, skip this cycle rather than retrying every tick.
        boolean targetInCobweb = worldBlockIsCobweb(target, target.getBlockPos())
            || worldBlockIsCobweb(target, target.getBlockPos().up());
        if (profile.hitweb && !targetInCobweb && brain.successfulHitsSinceHitweb >= brain.nextHitWebAt
            && tick - brain.lastHitWebTick >= 12) {
            if (!chance(profile.hitwebChance)) {
                brain.successfulHitsSinceHitweb = 0;
                brain.nextHitWebAt = nextHitWebThreshold();
            } else if (tryQueue(bot, target, behind, tick, brain, true)) {
                brain.successfulHitsSinceHitweb = 0;
                brain.nextHitWebAt = nextHitWebThreshold();
                brain.lastHitWebTick = tick;
                return true;
            }
        }

        // Stunweb follows a shield break and a follow-up hit, with a random 2-6 tick wait.
        if (profile.stunWeb && brain.targetShieldDropTicks >= 0
            && brain.targetShieldDropTicks <= 16 && target.getHealth() < brain.lastTargetHealth
            && tick - brain.lastStunWebTick >= 30
            && tryQueue(bot, target, targetFeet, tick, brain, true)) {
            brain.lastStunWebTick = tick;
            brain.targetShieldDropTicks = -1;
            return true;
        }

        // Headweb is reserved for targets next to a wall or beneath a ceiling.
        if (profile.headweb && hasNearbySupport(bot.getEntityWorld(), head)
            && target.getVelocity().horizontalLengthSquared() > 0.015
            && RANDOM.nextFloat() < (difficulty.equals("hard") ? 0.22f : difficulty.equals("medium") ? 0.096f : 0.12f)
            && tryQueue(bot, target, head, tick, brain, false)) return true;

        // Web bubble: a rare emergency escape when the bot is near defeat.
        if (!reducedWebReserve && profile.webBubble && tick - brain.lastBubbleTick >= 100
            && bot.getHealth() <= 4.0f && target.getHealth() >= bot.getHealth() + 4.0f
            && RANDOM.nextFloat() < (difficulty.equals("medium") ? 0.20f : 0.25f) && tryQueue(bot, target, bot.getBlockPos(), tick, brain, false)) {
            brain.lastBubbleTick = tick;
            return true;
        }

        // Counterweb: if the bot is webbed, occasionally answer a nearby webbed target.
        if (!reducedWebReserve && profile.counterweb && bot.getEntityWorld().getBlockState(bot.getBlockPos()).isOf(Blocks.COBWEB)
            && bot.getEntityWorld().getBlockState(targetFeet).isOf(Blocks.COBWEB)
            && RANDOM.nextFloat() < (difficulty.equals("medium") ? 0.16f : 0.20f) && tryQueue(bot, target, behind, tick, brain, false)) return true;

        brain.lastTargetHealth = target.getHealth();
        return false;
    }

    private static boolean tryQueue(ServerPlayerEntity bot, LivingEntity target, BlockPos pos, long tick, Brain brain, boolean allowCloseRange) {
        double targetDistance = Math.sqrt(bot.squaredDistanceTo(target));
        if (targetDistance > 3.5 || (!allowCloseRange && targetDistance < 2.4)) return false;
        World world = bot.getEntityWorld();
        if (!isSafePlacement(world, pos)) return false;
        int webSlot = findCobweb(bot);
        if (webSlot < 0) return false;
        PlayerInventory inventory = bot.getInventory();
        int previous = inventory.getSelectedSlot();
        if (webSlot >= 9) {
            inventory.swapSlotWithHotbar(webSlot);
            webSlot = previous;
        }
        inventory.setSelectedSlot(webSlot);
        aimAt(bot, pos);
        brain.pending = new Pending(pos.toImmutable(), webSlot, previous, tick + 1);
        return true;
    }

    /** Run emergency water escape independently of cobweb placement and kit checks. */
    public static void tickWateringAway(ServerPlayerEntity bot, String difficulty, long tick) {
        if (bot == null || !bot.isAlive()) return;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuidAsString(), ignored -> new Brain());
        handleWateringAway(bot, null, difficulty, tick, brain);
    }

    private static void handleWateringAway(ServerPlayerEntity bot, LivingEntity target, String difficulty,
                                             long tick, Brain brain) {
        if (!CobwebConfig.forDifficulty(difficulty).wateringAway) return;
        World world = bot.getEntityWorld();
        PlayerInventory inventory = bot.getInventory();

        if (brain.waterPos != null) {
            if (tick - brain.waterPlacedTick >= Math.max(1, brain.waterReturnTicks)) {
                if (world.getBlockState(brain.waterPos).isOf(Blocks.WATER)) {
                    world.setBlockState(brain.waterPos, Blocks.AIR.getDefaultState());
                    world.playSound(null, brain.waterPos, SoundEvents.ITEM_BUCKET_FILL,
                        SoundCategory.BLOCKS, 1.0f, 1.0f);
                }
                if (brain.waterSlot >= 0 && brain.waterSlot < inventory.size()) {
                    inventory.setStack(brain.waterSlot, Items.WATER_BUCKET.getDefaultStack());
                }
                if (brain.waterPreviousSlot >= 0) inventory.setSelectedSlot(brain.waterPreviousSlot);
                brain.waterPos = null;
                brain.waterPlacedTick = -1;
                brain.waterSlot = -1;
                brain.waterPreviousSlot = -1;
                brain.hitsWhileWebbed = 0;
                brain.waterHitThreshold = 3 + RANDOM.nextInt(3);
                brain.waterReactionTicks = -1;
            }
            return;
        }

        BlockPos feet = bot.getBlockPos();
        BlockPos eyeBlock = BlockPos.ofFloored(bot.getEyePos());
        BlockPos headBlock = feet.up();
        BlockPos webPos = world.getBlockState(feet).isOf(Blocks.COBWEB) ? feet
            : world.getBlockState(eyeBlock).isOf(Blocks.COBWEB) ? eyeBlock
            : world.getBlockState(headBlock).isOf(Blocks.COBWEB) ? headBlock : null;
        if (webPos == null) {
            brain.waterReactionTicks = -1;
            brain.hitsWhileWebbed = 0;
            brain.waterHitThreshold = 3 + RANDOM.nextInt(3);
            brain.nextWebCheckTick = tick + 60;
            return;
        }
        // A team-fight escape is only triggered when at least two other players
        // or bots are within five blocks of the trapped bot.
        if (tick < brain.waterCooldownUntil) return;
        if (tick < brain.nextWebCheckTick) return;
        if (countNearbyPlayers(bot, 5.0) < 2) {
            brain.waterReactionTicks = -1;
            brain.nextWebCheckTick = tick + 5;
            return;
        }
        // Successful water escapes are rate-limited to three seconds.
        brain.nextWebCheckTick = tick + 60;
        brain.waterReactionTicks = 1;
        if (target != null && "medium".equals(difficulty)) {
            double distance = Math.sqrt(bot.squaredDistanceTo(target));
            if (distance < 3.0 || distance > 6.0) return;
        }
        if (brain.waterReactionTicks < 0) return;
        if (brain.waterReactionTicks > 0 && --brain.waterReactionTicks > 0) return;
        if (tick < brain.waterCooldownUntil) return;

        int slot = -1;
        for (int i = 0; i < inventory.size(); i++) {
            if (!inventory.getStack(i).isEmpty() && inventory.getStack(i).isOf(Items.WATER_BUCKET)) {
                slot = i;
                break;
            }
        }
        if (slot < 0) {
            brain.waterReactionTicks = -1;
            return;
        }
        int previous = inventory.getSelectedSlot();
        if (slot >= 9) {
            inventory.swapSlotWithHotbar(slot);
            slot = previous;
        }
        inventory.setSelectedSlot(slot);
        aimAt(bot, webPos);
        BlockPos waterPlacePos = findWaterAir(world, webPos);
        if (waterPlacePos != null && world.getBlockState(waterPlacePos).isAir()) {
            world.setBlockState(waterPlacePos, Blocks.WATER.getDefaultState());
            world.playSound(null, waterPlacePos, SoundEvents.ITEM_BUCKET_EMPTY,
                SoundCategory.BLOCKS, 1.0f, 1.0f);
            inventory.setStack(slot, Items.BUCKET.getDefaultStack());
            brain.waterPos = waterPlacePos.toImmutable();
            brain.waterPlacedTick = tick;
            brain.waterReturnTicks = countNearbyCobwebBlocks(world, bot.getBlockPos()) >= 3 ? 12 : 6;
            brain.waterCooldownUntil = tick + 60;
            brain.waterSlot = slot;
            brain.waterPreviousSlot = previous;
        } else {
            inventory.setSelectedSlot(previous);
            brain.waterReactionTicks = -1;
        }
    }

    private static int countNearbyPlayers(ServerPlayerEntity bot, double radius) {
        double radiusSquared = radius * radius;
        return (int) bot.getEntityWorld().getPlayers().stream()
            .filter(player -> player != bot && player.isAlive()
                && bot.squaredDistanceTo(player) <= radiusSquared)
            .count();
    }

    private static BlockPos findWaterAir(World world, BlockPos webPos) {
        // Water must be placed directly above the cobweb, never inside it or beside it.
        BlockPos above = webPos.up();
        return world.getBlockState(above).isAir() ? above : null;
    }

    private static int countNearbyCobwebBlocks(World world, BlockPos center) {
        int count = 0;
        for (int x = -2; x <= 2; x++) for (int y = -2; y <= 2; y++) for (int z = -2; z <= 2; z++) {
            if (x * x + y * y + z * z > 4) continue;
            if (world.getBlockState(center.add(x, y, z)).isOf(Blocks.COBWEB)) count++;
        }
        return count;
    }

    private static boolean handlePressurePlateWebbing(LivingEntity target, long tick, Brain brain) {
        if (!(target instanceof PlayerEntity player)) return false;
        World world = target.getEntityWorld();
        BlockPos feet = target.getBlockPos();
        boolean headWebbed = world.getBlockState(feet.up()).isOf(Blocks.COBWEB);
        if (!headWebbed) {
            brain.pressurePlateReactionTicks = -1;
            return false;
        }
        if (brain.pressurePlateReactionTicks < 0) {
            brain.pressurePlateReactionTicks = 5 + RANDOM.nextInt(6);
            return false;
        }
        if (--brain.pressurePlateReactionTicks > 0) return false;

        int slot = -1;
        String itemId = null;
        for (int i = 0; i < player.getInventory().size(); i++) {
            ItemStack stack = player.getInventory().getStack(i);
            if (stack.isEmpty()) continue;
            String id = Registries.ITEM.getId(stack.getItem()).getPath();
            if (id.endsWith("pressure_plate")) {
                slot = i;
                itemId = id;
                break;
            }
        }
        if (slot < 0 || itemId == null) {
            brain.pressurePlateReactionTicks = 5 + RANDOM.nextInt(6);
            return false;
        }

        BlockState existing = world.getBlockState(feet);
        if (existing.isOf(Blocks.COBWEB)) {
            world.setBlockState(feet, Blocks.AIR.getDefaultState());
            existing = world.getBlockState(feet);
        }
        if (!existing.isAir()) {
            brain.pressurePlateReactionTicks = 5 + RANDOM.nextInt(6);
            return false;
        }
        var plate = Registries.BLOCK.get(Identifier.of("minecraft", itemId));
        BlockState plateState = plate.getDefaultState();
        if (plate == Blocks.AIR || !plateState.canPlaceAt(world, feet)) {
            brain.pressurePlateReactionTicks = 5 + RANDOM.nextInt(6);
            return false;
        }
        world.setBlockState(feet, plateState);
        player.getInventory().getStack(slot).decrement(1);
        brain.pressurePlateReactionTicks = -1;
        return true;
    }

    private static boolean isSwordKit(ServerPlayerEntity bot) {
        boolean sword = false;
        var inventory = bot.getInventory();
        for (int i = 0; i < inventory.size(); i++) {
            ItemStack stack = inventory.getStack(i);
            if (stack.isEmpty()) continue;
            var item = stack.getItem();
            String path = Registries.ITEM.getId(item).getPath();
            if (path.endsWith("_sword")) sword = true;
            if (path.equals("shield") || path.equals("cobweb") || path.equals("wind_charge")
                || path.equals("mace") || path.equals("trident") || path.contains("spear")
                || path.contains("potion") || path.equals("splash_potion") || path.equals("lingering_potion")) {
                return false;
            }
        }
        return sword;
    }

    private static boolean hasUsableOpponentShield(LivingEntity target) {
        if (!(target instanceof PlayerEntity player)) return false;
        boolean shieldInHand = player.getMainHandStack().isOf(Items.SHIELD)
            || player.getOffHandStack().isOf(Items.SHIELD);
        if (!shieldInHand) return false;
        ItemStack shieldStack = player.getOffHandStack().isOf(Items.SHIELD)
            ? player.getOffHandStack() : player.getMainHandStack();
        return !player.getItemCooldownManager().isCoolingDown(shieldStack);
    }

    private static int countCobwebs(ServerPlayerEntity bot) {
        int count = 0;
        for (int i = 0; i < bot.getInventory().size(); i++) {
            ItemStack stack = bot.getInventory().getStack(i);
            if (!stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).getPath().equals("cobweb")) count += stack.getCount();
        }
        return count;
    }

    private static int findCobweb(ServerPlayerEntity bot) {
        PlayerInventory inventory = bot.getInventory();
        for (int i = 0; i < inventory.size(); i++) {
            ItemStack stack = inventory.getStack(i);
            if (!stack.isEmpty() && Registries.ITEM.getId(stack.getItem()).getPath().equals("cobweb")) return i;
        }
        return -1;
    }

    private static boolean isSafePlacement(World world, BlockPos pos) {
        BlockState existing = world.getBlockState(pos);
        if (!(existing.isAir() || existing.isOf(Blocks.SHORT_GRASS) || existing.isOf(Blocks.TALL_GRASS)
            || existing.isOf(Blocks.FERN) || existing.isOf(Blocks.LARGE_FERN))) return false;
        if (!hasNearbySupport(world, pos)) return false;
        BlockState state = Blocks.COBWEB.getDefaultState();
        return state.canPlaceAt(world, pos);
    }

    private static boolean hasNearbySupport(World world, BlockPos pos) {
        for (BlockPos neighbor : new BlockPos[]{pos.down(), pos.up(), pos.north(), pos.south(), pos.east(), pos.west()}) {
            BlockState support = world.getBlockState(neighbor);
            if (support.isSolidBlock(world, neighbor) && !support.isOf(Blocks.COBWEB) && !support.isOf(Blocks.WATER)) return true;
        }
        return false;
    }

    private static boolean isWebbedHead(ServerPlayerEntity bot) {
        return bot.getEntityWorld().getBlockState(bot.getBlockPos().up()).isOf(Blocks.COBWEB)
            || bot.getEntityWorld().getBlockState(BlockPos.ofFloored(bot.getEyePos())).isOf(Blocks.COBWEB);
    }

    private static boolean worldBlockIsCobweb(LivingEntity entity, BlockPos pos) {
        return entity.getEntityWorld().getBlockState(pos).isOf(Blocks.COBWEB);
    }

    private static boolean isFood(ItemStack stack) {
        if (stack.isEmpty()) return false;
        String id = Registries.ITEM.getId(stack.getItem()).getPath();
        return id.contains("apple") || id.contains("bread") || id.contains("beef")
            || id.contains("porkchop") || id.contains("chicken") || id.contains("mutton")
            || id.contains("rabbit") || id.contains("cod") || id.contains("salmon")
            || id.contains("potato") || id.contains("carrot") || id.contains("stew")
            || id.contains("cookie") || id.contains("melon") || id.contains("chorus_fruit");
    }

    private static BlockPos behindTarget(LivingEntity target) {
        double yaw = Math.toRadians(target.getYaw());
        double x = target.getX() + Math.sin(yaw) * 0.9;
        double z = target.getZ() - Math.cos(yaw) * 0.9;
        return BlockPos.ofFloored(x, target.getY(), z);
    }

    private static void aimAt(ServerPlayerEntity bot, BlockPos pos) {
        Vec3d from = bot.getEyePos();
        Vec3d to = Vec3d.ofCenter(pos);
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float)(Math.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float pitch = (float)(-Math.atan2(dy, horizontal) * 180.0 / Math.PI);
        bot.setYaw(MathHelper.wrapDegrees(yaw));
        bot.setHeadYaw(bot.getYaw());
        bot.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
    }

    /** Called by combat tracking only when the target's health actually drops from a bot hit. */
    public static void recordSuccessfulHit(ServerPlayerEntity bot, LivingEntity target) {
        if (bot == null || target == null) return;
        Brain brain = BRAINS.computeIfAbsent(bot.getUuidAsString(), ignored -> new Brain());
        if (!target.getUuid().equals(brain.target)) {
            brain.target = target.getUuid();
            brain.successfulHitsSinceHitweb = 0;
            brain.nextHitWebAt = nextHitWebThreshold();
        }
        brain.successfulHitsSinceHitweb++;
    }

    private static int nextHitWebThreshold() {
        return switch (RANDOM.nextInt(3)) {
            case 0 -> 6;
            case 1 -> 8;
            default -> 10;
        };
    }

    private static boolean chance(int percent) {
        return RANDOM.nextInt(100) < Math.max(0, Math.min(100, percent));
    }
}
