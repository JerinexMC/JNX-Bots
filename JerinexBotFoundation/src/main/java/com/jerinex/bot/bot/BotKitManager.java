package com.jerinex.bot.bot;

import com.google.gson.*;
import com.mojang.brigadier.StringReader;
import com.mojang.serialization.JsonOps;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.StringNbtReader;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class BotKitManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("jerinexbot-kits.json");
    private static final Path RANDOM_WEIGHTS_FILE = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("jerinexbot-kit-weights.json");
    private static final Map<String, JsonElement> CUSTOM_KITS = new TreeMap<>();
    private static final Set<String> BUILT_INS = Set.of("sword", "money_smp", "diamond_smp", "netherite_smp", "weak", "weakkits");
    private static boolean loaded;
    private BotKitManager() {}

    public static synchronized boolean create(String name, ServerPlayerEntity source, MinecraftServer server) {
        if (name == null || name.isBlank() || source == null || server == null || isBuiltIn(name)) return false;
        try {
            RegistryOps<JsonElement> ops = RegistryOps.of(JsonOps.INSTANCE, server.getRegistryManager());
            JsonObject encoded = new JsonObject();
            var inventory = source.getInventory();
            for (int slot = 0; slot < inventory.size(); slot++) {
                ItemStack stack = inventory.getStack(slot);
                if (stack.isEmpty()) {
                    encoded.add(Integer.toString(slot), JsonNull.INSTANCE);
                } else {
                    JsonElement data = ItemStack.CODEC.encodeStart(ops, stack.copy()).getOrThrow();
                    encoded.add(Integer.toString(slot), data);
                }
            }
            ensureLoaded();
            CUSTOM_KITS.put(normalize(name), encoded);
            return save();
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not create kit '" + name + "':");
            exception.printStackTrace(System.err);
            return false;
        }
    }

    public static synchronized boolean give(String kitName, ServerPlayerEntity recipient, MinecraftServer server) {
        if (recipient == null || server == null || kitName == null) return false;
        try {
            RegistryOps<JsonElement> jsonOps = RegistryOps.of(JsonOps.INSTANCE, server.getRegistryManager());
            RegistryOps<NbtElement> nbtOps = RegistryOps.of(NbtOps.INSTANCE, server.getRegistryManager());
            JsonElement encoded = isBuiltIn(kitName) ? buildPreset(normalize(kitName), nbtOps) : custom(normalize(kitName));
            if (encoded == null) return false;
            List<ItemStack> decoded = new ArrayList<>(recipient.getInventory().size());
            for (int slot = 0; slot < recipient.getInventory().size(); slot++) {
                JsonElement element = encoded.isJsonObject()
                    ? encoded.getAsJsonObject().get(Integer.toString(slot))
                    : (encoded.isJsonArray() && slot < encoded.getAsJsonArray().size()
                        ? encoded.getAsJsonArray().get(slot) : null);
                if (element == null || element.isJsonNull()) {
                    decoded.add(ItemStack.EMPTY);
                    continue;
                }

                ItemStack parsed;
                try {
                    if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                        // Compatibility with kits saved by older versions as SNBT strings.
                        NbtElement legacyNbt = StringNbtReader.fromOps(NbtOps.INSTANCE)
                            .read(new StringReader(element.getAsString()));
                        JsonElement legacyJson = NbtOps.INSTANCE.convertTo(JsonOps.INSTANCE, legacyNbt);
                        // Older kit files store empty inventory slots as SNBT ItemStacks
                        // with id=minecraft:air. ItemStack.CODEC rejects air instead of
                        // decoding it as an empty stack, so recognize it before parsing.
                        parsed = isAirStackElement(legacyJson)
                            ? ItemStack.EMPTY
                            : ItemStack.CODEC.parse(nbtOps, legacyNbt).getOrThrow().copy();
                    } else if (isAirStackElement(element)) {
                        parsed = ItemStack.EMPTY;
                    } else {
                        // New kits use the registry-aware JSON codec. Fall back to the
                        // previous NBT conversion for older JSON-shaped kit entries.
                        try {
                            parsed = ItemStack.CODEC.parse(jsonOps, element).getOrThrow().copy();
                        } catch (RuntimeException jsonFailure) {
                            NbtElement legacyNbt = JsonOps.INSTANCE.convertTo(NbtOps.INSTANCE, element);
                            parsed = ItemStack.CODEC.parse(nbtOps, legacyNbt).getOrThrow().copy();
                        }
                    }
                } catch (Exception slotFailure) {
                    throw new IllegalStateException("Could not decode inventory slot " + slot
                        + " from kit '" + kitName + "': " + slotFailure.getMessage(), slotFailure);
                }
                decoded.add(parsed.isEmpty() ? ItemStack.EMPTY : parsed);
            }
            var inventory = recipient.getInventory();
            for (int slot = 0; slot < inventory.size(); slot++) inventory.setStack(slot, decoded.get(slot));
            inventory.markDirty();
            recipient.currentScreenHandler.sendContentUpdates();
            recipient.playerScreenHandler.sendContentUpdates();
            return true;
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not give kit '" + kitName + "' to " + recipient.getName().getString() + ":");
            exception.printStackTrace(System.err);
            return false;
        }
    }

    private static boolean isAirStackElement(JsonElement element) {
        if (element == null || !element.isJsonObject()) return false;
        JsonObject object = element.getAsJsonObject();
        JsonElement id = object.get("id");
        if (id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()) {
            String itemId = id.getAsString();
            if ("air".equals(itemId) || "minecraft:air".equals(itemId)) return true;
        }
        JsonElement count = object.get("count");
        return count != null && count.isJsonPrimitive()
            && count.getAsJsonPrimitive().isNumber() && count.getAsInt() <= 0;
    }

    private static JsonElement custom(String key) { ensureLoaded(); return CUSTOM_KITS.get(key); }
    public static synchronized boolean exists(String name) { return name != null && (isBuiltIn(name) || custom(normalize(name)) != null); }

    /** Pick a kit using optional percentage weights from config/jerinexbot-kit-weights.json. */
    public static synchronized String randomKit() {
        List<String> available = names();
        if (available.isEmpty()) return null;
        Map<String, Double> weights = new LinkedHashMap<>();
        try {
            if (Files.exists(RANDOM_WEIGHTS_FILE)) {
                JsonObject configured = JsonParser.parseString(Files.readString(RANDOM_WEIGHTS_FILE)).getAsJsonObject();
                for (Map.Entry<String, JsonElement> entry : configured.entrySet()) {
                    String name = normalize(entry.getKey());
                    if (!available.contains(name) || !entry.getValue().isJsonPrimitive()
                        || !entry.getValue().getAsJsonPrimitive().isNumber()) continue;
                    double weight = entry.getValue().getAsDouble();
                    if (Double.isFinite(weight) && weight > 0.0) weights.put(name, weight);
                }
            }
        } catch (Exception exception) {
            System.err.println("[JerinexBot] Could not read kit weights: " + exception.getMessage());
        }
        if (weights.isEmpty()) return available.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(available.size()));
        double total = weights.values().stream().mapToDouble(Double::doubleValue).sum();
        double roll = java.util.concurrent.ThreadLocalRandom.current().nextDouble(total);
        for (Map.Entry<String, Double> entry : weights.entrySet()) {
            roll -= entry.getValue();
            if (roll < 0.0) return entry.getKey();
        }
        return weights.keySet().iterator().next();
    }

    private static JsonArray buildPreset(String name, RegistryOps<NbtElement> ops) {
        JsonArray a = new JsonArray();
        for (int i = 0; i < 41; i++) a.add(JsonParser.parseString("{\"id\":\"minecraft:air\",\"count\":0}"));
        if (name.equals("weak") || name.equals("weakkits")) return buildWeakPreset();
        if (name.equals("sword")) {
            armor(a, "diamond", false);
            put(a, 1, "diamond_sword", 1, null);
            return a;
        }
        boolean money = name.equals("money_smp");
        boolean diamond = name.equals("diamond_smp");
        boolean netherite = name.equals("netherite_smp");
        if (!money && !diamond && !netherite) return null;
        String material = netherite ? "netherite" : "diamond";
        armor(a, material, true);
        put(a, 40, "shield", 1, ench("unbreaking",3,"mending",1));
        put(a, 0, (money || netherite ? "netherite" : "diamond") + "_sword", 1,
            swordEnchants(netherite));
        put(a, 1, (money || netherite ? "netherite" : "diamond") + "_axe", 1, axeEnchants());
        put(a, 2, (money || netherite ? "netherite" : "diamond") + "_pickaxe", 1, ench("efficiency",5,"fortune",3,"unbreaking",3,"mending",1));
        if (money) {
            put(a,3,"splash_potion",1,potion("strong_healing"));
            put(a,4,"golden_apple",64,null); put(a,5,"water_bucket",1,null);
            put(a,6,"cobweb",64,null); put(a,7,"wind_charge",64,null); put(a,8,"totem_of_undying",1,null);
            int s=9; for(int i=0;i<3;i++) put(a,s++,"splash_potion",1,potion("weaving"));
            for(int i=0;i<2;i++) put(a,s++,"splash_potion",1,potion("strong_swiftness"));
            for(int i=0;i<13;i++) put(a,s++,"splash_potion",1,potion("strong_strength"));
            put(a,27,"experience_bottle",64,null); put(a,29,"experience_bottle",64,null);
            put(a,30,"splash_potion",1,potion("strong_healing")); put(a,31,"blue_ice",64,null);
            put(a,32,"cobweb",64,null); put(a,33,"golden_apple",64,null);
            put(a,34,"splash_potion",1,potion("strong_healing")); put(a,35,"totem_of_undying",1,null);
        } else {
            if (diamond) put(a,3,"ender_pearl",16,null); else put(a,3,"ender_pearl",16,null);
            put(a,4,"golden_apple",64,null);
            if (diamond) {
                put(a,5,"water_bucket",1,null);
                put(a,6,"cobweb",64,null);
                put(a,7,"wind_charge",64,null);
                put(a,8,"totem_of_undying",1,null);
            } else {
                put(a,5,"cobweb",64,null);
                put(a,6,"wind_charge",64,null);
                put(a,7,"totem_of_undying",1,null);
            }
            int s=9;
            for(int i=0;i<3;i++) put(a,s++,"splash_potion",1,potion("long_fire_resistance"));
            for(int i=0;i<2;i++) put(a,s++,"splash_potion",1,potion("strong_swiftness"));
            for(int i=0;i<13;i++) put(a,s++,"splash_potion",1,potion("strong_strength"));
            put(a,27,"experience_bottle",64,null); put(a,29,"experience_bottle",64,null);
            put(a,30,"ender_pearl",16,null); put(a,31,"blue_ice",64,null);
            put(a,32,"cobweb",64,null); put(a,33,"golden_apple",64,null);
            if (netherite) put(a,34,"chorus_fruit",64,null);
            put(a,35,"totem_of_undying",1,null);
        }
        return a;
    }

    private static JsonArray buildWeakPreset() {
        JsonArray a = new JsonArray();
        for (int i = 0; i < 41; i++) a.add(JsonParser.parseString("{\"id\":\"minecraft:air\",\"count\":0}"));
        ThreadLocalRandom r = ThreadLocalRandom.current();

        String[] helmets = {"", "", "", "leather_helmet", "leather_helmet", "leather_helmet", "leather_helmet",
            "chainmail_helmet", "chainmail_helmet", "golden_helmet", "golden_helmet",
            "iron_helmet", "iron_helmet", "iron_helmet", "turtle_helmet", "carved_pumpkin"};
        String[] chests = {"", "leather_chestplate", "leather_chestplate", "chainmail_chestplate",
            "golden_chestplate", "iron_chestplate"};
        String[] legs = {"", "leather_leggings", "leather_leggings", "chainmail_leggings",
            "golden_leggings", "iron_leggings"};
        String[] boots = {"", "leather_boots", "leather_boots", "chainmail_boots",
            "golden_boots", "iron_boots"};
        weakArmor(a, 39, helmets[r.nextInt(helmets.length)], r);
        weakArmor(a, 38, chests[r.nextInt(chests.length)], r);
        weakArmor(a, 37, legs[r.nextInt(legs.length)], r);
        weakArmor(a, 36, boots[r.nextInt(boots.length)], r);

        String[] hands = {"wooden_sword", "stone_sword", "golden_sword", "iron_sword",
            "wooden_axe", "stone_axe", "golden_axe", "iron_axe",
            "wooden_pickaxe", "stone_pickaxe", "iron_pickaxe", "wooden_shovel",
            "stone_shovel", "wooden_hoe", "bow", "crossbow", "fishing_rod",
            "flint_and_steel", "water_bucket", "lava_bucket", "shears", "stick", "cobblestone", "dirt", "oak_planks"};
        String main = hands[r.nextInt(hands.length)];
        weakPut(a, 0, main, Set.of("cobblestone", "dirt", "oak_planks").contains(main) ? r.nextInt(1, 17) : 1, null, "iron_sword".equals(main) ? r.nextInt(195, 246) : null);
        if ("bow".equals(main)) weakPut(a, 1, "arrow", r.nextInt(1, 6), null, null);
        if ("crossbow".equals(main) && r.nextBoolean()) weakPut(a, 1, "arrow", 1, null, null);
        if (r.nextBoolean()) {
            String[] blocks = {"cobblestone", "dirt", "oak_planks"};
            String block = blocks[r.nextInt(blocks.length)];
            weakPut(a, r.nextInt(2, 9), block, r.nextInt(1, 17), null, null);
        }

        String[] offhand = {"", "shield", "shield", "torch", "cobblestone", "dirt", "oak_planks",
            "bread", "baked_potato", "cooked_beef", "cooked_porkchop", "cooked_chicken",
            "beef", "chicken", "sweet_berries", "rotten_flesh", "apple", "poisonous_potato",
            "dried_kelp", "feather", "poppy", "dandelion", "bone", "string", "flint",
            "stick", "bowl", "raw_iron", "coal", "compass", "clock", "arrow", "snowball", "egg"};
        String off = offhand[r.nextInt(offhand.length)];
        if (!off.isEmpty()) {
            int count = switch (off) {
                case "torch" -> r.nextInt(1, 5);
                case "cobblestone", "dirt", "oak_planks" -> r.nextInt(1, 17);
                case "bread" -> r.nextInt(1, 6);
                case "baked_potato" -> r.nextInt(1, 5);
                case "dried_kelp" -> r.nextInt(1, 6);
                case "cooked_beef", "cooked_porkchop" -> r.nextInt(1, 3);
                case "raw_iron", "cooked_chicken" -> r.nextInt(1, 4);
                case "rotten_flesh" -> r.nextInt(1, 7);
                case "coal" -> r.nextInt(1, 5);
                case "sweet_berries" -> r.nextInt(2, 9);
                case "apple", "egg" -> r.nextInt(1, 3);
                case "arrow" -> r.nextInt(1, 4);
                case "snowball" -> r.nextInt(1, 5);
                default -> 1;
            };
            weakPut(a, 40, off, count, null,
                "shield".equals(off) && r.nextBoolean() ? r.nextInt(285, 335) : null);
        }
        return a;
    }

    private static void weakArmor(JsonArray a, int slot, String item, ThreadLocalRandom random) {
        if (item == null || item.isEmpty()) return;
        Integer dye = null;
        if (item.startsWith("leather_")) {
            int style = random.nextInt(3);
            dye = style == 0 ? null : (style == 1 ? 0x171717 : random.nextInt(0x1000000));
        }
        weakPut(a, slot, item, 1, dye, null);
    }

    private static void weakPut(JsonArray a, int slot, String item, int count, Integer dye, Integer damage) {
        JsonObject stack = new JsonObject();
        stack.addProperty("id", "minecraft:" + item);
        stack.addProperty("count", count);
        if (dye != null || damage != null) {
            JsonObject components = new JsonObject();
            if (dye != null) components.addProperty("minecraft:dyed_color", dye);
            if (damage != null) components.addProperty("minecraft:damage", damage);
            stack.add("components", components);
        }
        a.set(slot, stack);
    }

    private static void armor(JsonArray a, String material, boolean enchanted) {
        Map<String,Integer> helmet=enchanted?ench("protection",4,"respiration",3,"aqua_affinity",1,"unbreaking",3,"mending",1):null;
        Map<String,Integer> chest=enchanted?ench("protection",4,"unbreaking",3,"mending",1):null;
        Map<String,Integer> legs=enchanted?ench("protection",4,"swift_sneak",3,"unbreaking",3,"mending",1):null;
        Map<String,Integer> boots=enchanted?ench("protection",4,"feather_falling",4,"depth_strider",3,"unbreaking",3,"mending",1):null;
        put(a,39,material+"_helmet",1,helmet); put(a,38,material+"_chestplate",1,chest);
        put(a,37,material+"_leggings",1,legs); put(a,36,material+"_boots",1,boots);
    }
    private static Map<String,Integer> swordEnchants(boolean knockback) {
        Map<String,Integer> m=ench("sharpness",5,"looting",3,"sweeping_edge",3,"unbreaking",3,"mending",1);
        if(knockback) m.put("knockback",1);
        return m;
    }
    private static Map<String,Integer> axeEnchants() { return ench("sharpness",5,"efficiency",5,"silk_touch",1,"unbreaking",3,"mending",1); }
    private static Map<String,Integer> ench(Object... pairs) {
        Map<String,Integer> m=new LinkedHashMap<>();
        for(int i=0;i<pairs.length;i+=2) m.put((String)pairs[i],(Integer)pairs[i+1]);
        return m;
    }
    private static Map<String,Object> potion(String id) {
        return Map.of("potion_contents", Map.of("potion","minecraft:"+id));
    }
    private static void put(JsonArray a, int slot, String item, int count, Map<String,?> components) {
        JsonObject o=new JsonObject(); o.addProperty("id","minecraft:"+item); o.addProperty("count",count);
        if(components!=null) {
            JsonObject c=new JsonObject();
            JsonObject enchantments=new JsonObject();
            for(var e:components.entrySet()) {
                if(e.getKey().equals("potion_contents")) {
                    c.add("minecraft:potion_contents",GSON.toJsonTree(e.getValue()));
                } else if(e.getValue() instanceof Number level) {
                    enchantments.addProperty(e.getKey(),level.intValue());
                }
            }
            if(enchantments.size()>0) c.add("minecraft:enchantments",enchantments);
            o.add("components",c);
        }
        a.set(slot,o);
    }

    public static synchronized boolean delete(String name) {
        if (isBuiltIn(name)) return false;
        ensureLoaded();
        boolean removed=CUSTOM_KITS.remove(normalize(name))!=null;
        return !removed || save() ? removed : false;
    }
    public static synchronized List<String> names() {
        ensureLoaded();
        List<String> names=new ArrayList<>(BUILT_INS); names.addAll(CUSTOM_KITS.keySet());
        names.sort(String.CASE_INSENSITIVE_ORDER); return List.copyOf(names);
    }
    public static boolean isBuiltIn(String name) { return name!=null && BUILT_INS.contains(normalize(name)); }
    private static String normalize(String name) { return name.toLowerCase(Locale.ROOT); }
    private static void ensureLoaded() {
        if(loaded)return; loaded=true;
        try {
            if(!Files.exists(FILE))return;
            JsonObject root=JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
            for(Map.Entry<String,JsonElement> e:root.entrySet())
                if((e.getValue().isJsonArray() || e.getValue().isJsonObject())&&!isBuiltIn(e.getKey())) CUSTOM_KITS.put(normalize(e.getKey()),e.getValue());
        } catch(Exception e){System.err.println("[JerinexBot] Could not load kits: "+e.getMessage());}
    }
    private static boolean save() {
        try {
            Files.createDirectories(FILE.getParent()); JsonObject root=new JsonObject();
            CUSTOM_KITS.forEach(root::add); Files.writeString(FILE,GSON.toJson(root)); return true;
        } catch(Exception e){System.err.println("[JerinexBot] Could not save kits:");e.printStackTrace(System.err);return false;}
    }
}