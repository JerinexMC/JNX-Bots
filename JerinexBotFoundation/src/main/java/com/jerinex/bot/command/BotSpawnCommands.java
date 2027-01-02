package com.jerinex.bot.command;

import com.jerinex.bot.bot.BotKitManager;
import com.jerinex.bot.bot.BotManager;
import com.jerinex.bot.bot.AudienceController;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.Team;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.server.MinecraftServer;
import com.jerinex.bot.bot.BotPlacedBlockTracker;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

public final class BotSpawnCommands {
    private static final List<String> EASY_NAMES = List.of(
        "Caeleryn","cjix","CraftedbyGalaxy_","Creeperman0104","dxvvid","Eazyscrool","ephestreal","F4STXR","FAZkeb","Fun1x",
        "helllz","HexArcane","Holzi91OG","ie6c","iloveamnaaa","imiendickenson","imzer0x_","israelopsec","ItsgreenYT","j9r_",
        "KaoriSakuramori","Krovyns","Layze0_","LebwomyJames","Lokan74","lqkyee","LY2O","Manax_","MINECRAFT_RT","mxcatzzz",
        "NitoGamerMC","Ozhirii","qPork","RainyFire","rShoyo","S4UR4J","shablol27","Shadow7262","Sihnxyy","snowfestc",
        "solinex7","SoundFan2","Thupan_Durlatki","TomLotti","u_ndrscr","wqlser","xCaRotT_T","Zahidegooner123","zAJv",
        "_Reformityy","32yoshi","42za","4xx0r","77chrome","a3pectdemoncpvp","Aarki_","Adolescencia","BarrieMan1","blackzyzx",
        "Blankxoo","crzy3000","Cuauholv","Cvrsee","dckyv2","DonutLord21_","drainvex","dropppedbypotato","Garc1ak","Gmaste"
    );

    private static final List<String> MEDIUM_NAMES = List.of(
        "XWzlF","yChim","1kvx","AngelsInTheSky","Archvale","BariCat_","Boonbash","CallmeLav","Ceezars_RL","ChungusNine",
        "CutestBunnyLava","d_u_p_i","D4ngerJay","dxrkpaper","Eriax_","FizixRyan","Frink_ing","golden_pincer","heatedmoments",
        "Ilovestarrynight","ItsNin","JonaszSpider","K4_r","lukaintokyo","MarcusTTV","Newo321","Reylotl","Sakauraa","Silphyfish",
        "Tackl","Trajjik999","Tuiheee","vo6t","Wallybri","Wasted_bobcho","WispRun","_xyloo","333307","57msdemon","6atlas7",
        "Argonnn","atimuaa","Ben_the_Impaler","BIG_ALL_IN","BladeXPower","BlqckyTV","Bugur","cheaterlistt","Cheifduck",
        "Chickenord","Cralle77","DKproboy","Dmba","Duckify_","DylPyckle14","EliteLBJ","ewcute","Eyerinse","Fitco","Floenst",
        "fr49","fwTao","Gxllly","ibrahim7847","jokertok","Kanyoi","Koalasoup","EU","looksmaxinglarp"
    );

    private static final List<String> HARD_NAMES = List.of(
        "Notluca1152","Qazi_","Spikly_","Stummpss","tridentlmao","unesdalakorai","usergogo","Willianda","zRinx","adrinicoo",
        "AleIsSanta","ArtificYT","C0RRUP1","CleanGrass","CruzMC","GlizzyDraka","imzj","Itz_Acee","L0gMain","lylaisfalse",
        "PiggySaints","Recost","RiceGrain200","ruzsbury","Scrilz","SyncOnJupiter","XeneB3x","xVoidZ111","yEmqire","ZeNain",
        "_Drid","akathene","Apollothegreat67","BetterCallYuko","bloodyo7","Cheappppp","CipiripiJoco","GeeGaw","GoatSnoxy",
        "grailll","HT3Catgirl","koynoga","LowIQApe","Moltas_","Nilo10","palokala","Philoromantic","Quencers","Qutiess",
        "RapidTheSanta","real3r","SNOWYLAPIS1","Staxes","StrangerToFriend","Trxbe","v2ec","vzrb","WindowsMoment","wPun",
        "xDarkWolfx_","xkubax_x","XxEvanGamez","ZellowwIsBANNED","19kGold","1by1legopiece","522nico","7thOfOctober2026",
        "Arctirist","Dan_Lax","Drop48FPS","ellocoGXT","ExclusiveZgjs","FazeTSM_Jerome69","investt","jjaack6","KvrsedMC"
    );

    private static final List<String> ALL_NAMES;
    static {
        List<String> names = new ArrayList<>();
        names.addAll(EASY_NAMES);
        names.addAll(MEDIUM_NAMES);
        names.addAll(HARD_NAMES);
        ALL_NAMES = List.copyOf(names);
    }

    private BotSpawnCommands() {}

    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(literal("nexbot")
            .then(literal("fight")
                .then(literal("-continue").executes(ctx -> {
                    int resumed = 0;
                    for (ServerPlayerEntity bot : BotManager.all()) {
                        if (bot == null || !bot.isAlive()) continue;
                        com.jerinex.bot.bot.BotAiController.clearTarget(bot.getName().getString());
                        resumed++;
                    }
                    int count = resumed;
                    ctx.getSource().sendFeedback(() -> Text.literal("Fight continued: reset target locks for " + count + " bots so they can reacquire opponents."), false);
                    return count;
                }))));
        dispatcher.register(literal("nexbot")
            .then(literal("1v1")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> { suggestKits(builder); return builder.buildFuture(); })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> { suggestModes(builder); return builder.buildFuture(); })
                        .executes(ctx -> startNvN(ctx.getSource(), 1, StringArgumentType.getString(ctx, "kit"), StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 1, StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("jump")
                .then(argument("count", IntegerArgumentType.integer(1, 20))
                    .then(argument("kit", StringArgumentType.word())
                        .suggests((ctx, builder) -> { suggestKits(builder); return builder.buildFuture(); })
                        .then(argument("mode", StringArgumentType.word())
                            .suggests((ctx, builder) -> { suggestModes(builder); return builder.buildFuture(); })
                            .executes(ctx -> startJump(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "count"), randomJumpStyle(), StringArgumentType.getString(ctx, "kit"), StringArgumentType.getString(ctx, "mode"))))
                        .executes(ctx -> startJump(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "count"), "rush", StringArgumentType.getString(ctx, "kit"), "default"))))));
        dispatcher.register(literal("nexbot")
            .then(literal("testjump")
                .then(argument("jumpstyle", StringArgumentType.word())
                    .suggests((ctx, builder) -> { for (String style : List.of("invis", "spread", "fakeout", "rush", "surround", "pincer", "decoy", "waves", "mixed", "elytra")) builder.suggest(style); return builder.buildFuture(); })
                    .then(argument("count", IntegerArgumentType.integer(1, 20))
                        .then(argument("kit", StringArgumentType.word())
                            .suggests((ctx, builder) -> { suggestKits(builder); return builder.buildFuture(); })
                            .then(argument("mode", StringArgumentType.word())
                                .suggests((ctx, builder) -> { suggestModes(builder); return builder.buildFuture(); })
                                .executes(ctx -> startJump(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "count"), StringArgumentType.getString(ctx, "jumpstyle"), StringArgumentType.getString(ctx, "kit"), StringArgumentType.getString(ctx, "mode")))))))));
        dispatcher.register(literal("nexbot")
            .then(literal("2v2")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 2,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 2,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("3v3")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 3,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 3,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("4v4")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 4,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 4,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("5v5")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 5,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 5,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("6v6")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 6,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 6,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("7v7")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 7,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 7,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("8v8")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 8,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 8,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("9v9")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 9,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 9,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("10v10")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 10,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 10,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("11v11")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 11,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 11,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("12v12")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 12,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 12,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("13v13")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 13,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 13,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("14v14")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 14,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 14,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("15v15")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 15,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 15,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("16v16")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 16,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 16,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("17v17")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 17,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 17,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("18v18")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 18,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 18,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("19v19")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 19,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 19,
                        StringArgumentType.getString(ctx, "kit"), "default")))));
        dispatcher.register(literal("nexbot")
            .then(literal("20v20")
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        suggestKits(builder);
                        return builder.buildFuture();
                    })
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> startNvN(ctx.getSource(), 20,
                            StringArgumentType.getString(ctx, "kit"),
                            StringArgumentType.getString(ctx, "mode"))))
                    .executes(ctx -> startNvN(ctx.getSource(), 20,
                        StringArgumentType.getString(ctx, "kit"), "default")))));


        dispatcher.register(literal("bot")
            .then(literal("spawn")
                .then(literal("random")
                    .executes(ctx -> spawnRandom(ctx.getSource(), "default"))
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> spawnRandom(ctx.getSource(), StringArgumentType.getString(ctx, "mode"))))))
            .then(literal("mass-spawn")
                .then(argument("count", IntegerArgumentType.integer(1, 100))
                    .executes(ctx -> massSpawn(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "count"), "default"))
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            suggestModes(builder);
                            return builder.buildFuture();
                        })
                        .executes(ctx -> massSpawn(ctx.getSource(),
                            IntegerArgumentType.getInteger(ctx, "count"),
                            StringArgumentType.getString(ctx, "mode")))))));
        dispatcher.register(literal("nexbot")
            .then(literal("mapclean").executes(ctx -> {
                int removed = BotPlacedBlockTracker.clearAll(ctx.getSource().getServer());
                ctx.getSource().sendFeedback(() -> Text.literal("Map cleaned: removed " + removed
                    + " tracked player-, bot-, setblock-, and fill-placed block(s)."), false);
                return removed;
            })));
        // Hidden optional FUN suffix: use an argument with empty suggestions so autocomplete never advertises it.
        for (int size = 1; size <= 20; size++) {
            final int teamSize = size;
            dispatcher.register(literal("nexbot").then(literal(size + "v" + size)
                .then(argument("kit", StringArgumentType.word())
                    .suggests((ctx, builder) -> { suggestKits(builder); return builder.buildFuture(); })
                    .then(argument("fun", StringArgumentType.word())
                        .suggests((ctx, builder) -> builder.buildFuture())
                        .executes(ctx -> "FUN".equalsIgnoreCase(StringArgumentType.getString(ctx, "fun"))
                            ? startNvN(ctx.getSource(), teamSize, StringArgumentType.getString(ctx, "kit"), "default", true) : 0))
                    .then(argument("mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> { suggestModes(builder); return builder.buildFuture(); })
                        .executes(ctx -> startNvN(ctx.getSource(), teamSize,
                            StringArgumentType.getString(ctx, "kit"), StringArgumentType.getString(ctx, "mode"), false))
                        .then(argument("fun", StringArgumentType.word())
                            .suggests((ctx, builder) -> builder.buildFuture())
                            .executes(ctx -> "FUN".equalsIgnoreCase(StringArgumentType.getString(ctx, "fun"))
                                ? startNvN(ctx.getSource(), teamSize, StringArgumentType.getString(ctx, "kit"),
                                    StringArgumentType.getString(ctx, "mode"), true) : 0))))));
        }
        dispatcher.register(literal("nexbot")
            .then(literal("audience")
                .then(literal("clear").executes(ctx -> {
                    int removed = AudienceController.clear(ctx.getSource().getServer());
                    ctx.getSource().sendFeedback(() -> Text.literal("Removed " + removed + " audience player(s)."), false);
                    return removed;
                }))
                .then(argument("shape", StringArgumentType.word())
                    .suggests((ctx, builder) -> {
                        for (String shape : List.of("circle", "square", "scrambled", "irregular", "random")) builder.suggest(shape);
                        return builder.buildFuture();
                    })
                    .then(argument("radius", IntegerArgumentType.integer(3, 64))
                        .then(argument("count", IntegerArgumentType.integer(1, 64))
                            .executes(ctx -> startAudience(ctx.getSource(),
                                StringArgumentType.getString(ctx, "shape"),
                                IntegerArgumentType.getInteger(ctx, "radius"),
                                IntegerArgumentType.getInteger(ctx, "count"), null))
                            .then(argument("kit", StringArgumentType.word())
                                .suggests((ctx, builder) -> { suggestKits(builder); return builder.buildFuture(); })
                                .executes(ctx -> startAudience(ctx.getSource(),
                                    StringArgumentType.getString(ctx, "shape"),
                                    IntegerArgumentType.getInteger(ctx, "radius"),
                                    IntegerArgumentType.getInteger(ctx, "count"),
                                    StringArgumentType.getString(ctx, "kit")))))))));

    }

    private static int startAudience(ServerCommandSource source, String shape, int radius, int count, String kit) {
        try {
            int spawned = AudienceController.spawn(source, shape, radius, count, kit);
            source.sendFeedback(() -> Text.literal("Audience spawned: " + spawned + "/" + count
                + " viewers (" + shape + ", radius " + radius + ")."
                + (kit == null ? " Naked." : " Kit: " + kit + ".")), false);
            return spawned;
        } catch (IllegalArgumentException exception) {
            source.sendError(Text.literal(exception.getMessage()));
            return 0;
        }
    }

    private static String randomJumpStyle() {
        return List.of("invis", "spread", "fakeout", "rush", "surround",
            "pincer", "decoy", "waves", "mixed", "elytra")
            .get(ThreadLocalRandom.current().nextInt(10));
    }

    private static int startJump(ServerCommandSource source, int count, String style, String kit, String mode) {
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) { source.sendError(Text.literal("Run this command as a player.")); return 0; }
        if (!kit.equalsIgnoreCase("random") && !BotKitManager.exists(kit)) { source.sendError(Text.literal("Unknown kit: " + kit)); return 0; }
        if (!validMode(mode)) { source.sendError(Text.literal("Mode must be default, easy, medium, hard, nn, or random.")); return 0; }
        int spawned = com.jerinex.bot.bot.JumpController.start(player, pickNames(count, mode, new HashSet<>()), style, kit, difficultyFor(mode), source);
        int staged = com.jerinex.bot.bot.JumpController.stagedReserveCount(player);
        if (spawned == 0) {
            source.sendError(Text.literal("Jump failed: no bots spawned. Check that bot names are available and a safe spawn position exists."));
        } else if (staged > 0) {
            source.sendFeedback(() -> Text.literal("Jump started: " + spawned + " active bait bot(s), " + staged
                + " staged reserve(s). Reserves deploy when the bait is hit or killed. Style: " + style + "."), false);
        } else {
            source.sendFeedback(() -> Text.literal("Jump started: " + spawned + "/" + count + " bots using " + style + "."), false);
        }
        return spawned;
    }
    private static void applyRandomTeamColors(Team playerTeam, Team botTeam) {
        // Pick from deliberately high-contrast pairs so the two sides cannot end
        // up with confusing near-matches such as blue versus aqua/light-blue.
        List<List<Formatting>> contrastingPairs = List.of(
            List.of(Formatting.RED, Formatting.BLUE),
            List.of(Formatting.YELLOW, Formatting.DARK_BLUE),
            List.of(Formatting.GREEN, Formatting.DARK_RED),
            List.of(Formatting.GOLD, Formatting.DARK_PURPLE),
            List.of(Formatting.AQUA, Formatting.DARK_RED),
            List.of(Formatting.LIGHT_PURPLE, Formatting.DARK_GREEN),
            List.of(Formatting.WHITE, Formatting.DARK_GRAY)
        );
        List<Formatting> pair = contrastingPairs.get(ThreadLocalRandom.current().nextInt(contrastingPairs.size()));
        boolean reverse = ThreadLocalRandom.current().nextBoolean();
        playerTeam.setColor(pair.get(reverse ? 1 : 0));
        botTeam.setColor(pair.get(reverse ? 0 : 1));
    }

    private static int startNvN(ServerCommandSource source, int teamSize, String kit, String mode) { return startNvN(source, teamSize, kit, mode, false); }

    private static int startNvN(ServerCommandSource source, int teamSize, String kit, String mode, boolean fun) {
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) {
            source.sendError(Text.literal("Run /nexbot " + teamSize + "v" + teamSize + " as a player."));
            return 0;
        }
        if (!kit.equalsIgnoreCase("random") && !BotKitManager.exists(kit)) {
            source.sendError(Text.literal("Unknown kit '" + kit + "'. Available kits: " + String.join(", ", BotKitManager.names())));
            return 0;
        }
        if (!validMode(mode)) {
            source.sendError(Text.literal("Mode must be default, easy, medium, hard, nn, or random."));
            return 0;
        }

        try {
            Team playerTeam = getOrCreateTeam(source, "TeamPlayer");
            Team botTeam = getOrCreateTeam(source, "TeamBot");
            playerTeam.setFriendlyFireAllowed(false);
            botTeam.setFriendlyFireAllowed(false);
            applyRandomTeamColors(playerTeam, botTeam);
            source.getServer().getScoreboard().addScoreHolderToTeam(player.getName().getString(), playerTeam);

            Set<String> used = new HashSet<>();
            List<String> allyNames = pickNames(teamSize - 1, mode, used);
            List<String> enemyNames = pickNames(teamSize, mode, used);
            if (allyNames.size() < teamSize - 1 || enemyNames.size() < teamSize) {
                source.sendError(Text.literal("Not enough unused names are available for a full " + teamSize + "v" + teamSize
                    + ". Despawn some named bots and try again."));
                return 0;
            }

            Vec3d forward = player.getRotationVec(1.0F);
            double baseX = player.getX();
            double baseZ = player.getZ();
            int spawned = 0;
            int kitsGiven = 0;
            int joined = 0;
            List<String> playerRoster = new ArrayList<>();
            List<String> botRoster = new ArrayList<>();
            playerRoster.add(player.getName().getString());

            for (int i = 0; i < (teamSize * 2 - 1); i++) {
                boolean ally = i < teamSize - 1;
                int teamIndex = ally ? i : i - (teamSize - 1);
                String name = ally ? allyNames.get(teamIndex) : enemyNames.get(teamIndex);
                double x;
                double z;
                if (ally) {
                    double angle = (Math.PI * 2.0 * i / Math.max(1, teamSize - 1)) + Math.PI / 4.0;
                    x = baseX + Math.cos(angle) * 3.0;
                    z = baseZ + Math.sin(angle) * 3.0;
                } else {
                    double side = (teamIndex - (teamSize - 1) / 2.0) * 2.2;
                    x = baseX + forward.x * 30.0 + (-forward.z) * side;
                    z = baseZ + forward.z * 30.0 + forward.x * side;
                }

                BlockPos safe = findSafeFeet(player.getEntityWorld(), x, z, player.getBlockPos().getY());
                if (safe == null) {
                    source.sendError(Text.literal("Could not find a safe spawn position for " + name + "; that bot was skipped."));
                    continue;
                }

                try {
                    ServerPlayerEntity bot = BotManager.spawnAt(name, source, difficultyFor(mode),
                        new Vec3d(safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5));
                    spawned++;
                    Team team = ally ? playerTeam : botTeam;
                    source.getServer().getScoreboard().addScoreHolderToTeam(name, team);
                    (ally ? playerRoster : botRoster).add(name);
                    String selectedKit = kit.equalsIgnoreCase("random") ? BotKitManager.randomKit() : kit;
                    if (selectedKit != null && BotManager.giveKitWhenRegistered(name, selectedKit, source.getServer())) kitsGiven++;
                    if (bot != null) joined++;
                } catch (Exception spawnFailure) {
                    source.sendError(Text.literal("Could not spawn " + name + ": " + spawnFailure.getMessage()));
                }
            }

            int totalSpawned = spawned;
            int totalKits = kitsGiven;
            int immediatelyRegistered = joined;
            com.jerinex.bot.bot.NvNFunController.start(source.getServer(), playerRoster, botRoster, fun);
            source.sendFeedback(() -> Text.literal(teamSize + "v" + teamSize + " started: you + "
                + (teamSize - 1) + " TeamPlayer bots versus " + teamSize + " TeamBot bots. "
                + "Spawn requests: " + totalSpawned + ", bots registered immediately: " + immediatelyRegistered
                + ", kits applied or queued: " + totalKits + ". TeamPlayer and TeamBot are ready."
                + (fun ? " FUN leaderboard + victory effects enabled!" : "")), false);
            return totalSpawned;
        } catch (Exception exception) {
            source.sendError(Text.literal("Could not start " + teamSize + "v" + teamSize + ": " + exception.getMessage()));
            return 0;
        }
    }

    private static int spawnRandom(ServerCommandSource source, String mode) {
        if (!validMode(mode)) {
            source.sendError(Text.literal("Mode must be default, easy, medium, hard, nn, or random."));
            return 0;
        }
        List<String> names = pickNames(1, mode, new HashSet<>());
        if (names.isEmpty()) {
            source.sendError(Text.literal("No unused bot names are available."));
            return 0;
        }
        return spawnOne(source, names.get(0), difficultyFor(mode), source.getPosition().add(1.5, 0, 1.5));
    }

    private static int massSpawn(ServerCommandSource source, int count, String mode) {
        if (!validMode(mode)) {
            source.sendError(Text.literal("Mode must be default, easy, medium, hard, nn, or random."));
            return 0;
        }
        Set<String> used = new HashSet<>();
        List<String> names = pickNames(count, mode, used);
        int spawned = 0;
        int skipped = 0;
        int baseY = source.getEntity() instanceof ServerPlayerEntity player ? player.getBlockPos().getY() : (int) source.getPosition().y;
        ServerWorld world = source.getWorld();
        for (int i = 0; i < names.size(); i++) {
            double angle = i * 2.399963229728653;
            double radius = 3.5 + 0.9 * Math.sqrt(i);
            double x = source.getPosition().x + Math.cos(angle) * radius;
            double z = source.getPosition().z + Math.sin(angle) * radius;
            BlockPos safe = findSafeFeet(world, x, z, baseY);
            if (safe == null) { skipped++; continue; }
            try {
                ServerPlayerEntity bot = BotManager.spawnAt(names.get(i), source, difficultyFor(mode),
                    new Vec3d(safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5));
                spawned++;
            } catch (Exception exception) {
                skipped++;
            }
        }
        int result = spawned;
        int omitted = skipped + (count - names.size());
        source.sendFeedback(() -> Text.literal("Mass spawn requested: " + result + "/" + count
            + " bot(s), mode " + mode + ". Skipped: " + omitted + "."), false);
        return spawned;
    }

    private static int spawnOne(ServerCommandSource source, String name, String difficulty, Vec3d position) {
        try {
            BlockPos safe = findSafeFeet(source.getWorld(), position.x, position.z, (int) Math.floor(position.y));
            if (safe == null) {
                source.sendError(Text.literal("No safe spawn position found nearby."));
                return 0;
            }
            BotManager.spawnAt(name, source, difficulty,
                new Vec3d(safe.getX() + 0.5, safe.getY(), safe.getZ() + 0.5));
            source.sendFeedback(() -> Text.literal("Random bot spawn requested: " + name + " (" + difficulty + ")."), false);
            return 1;
        } catch (Exception exception) {
            source.sendError(Text.literal("Could not spawn random bot: " + exception.getMessage()));
            return 0;
        }
    }

    private static Team getOrCreateTeam(ServerCommandSource source, String name) {
        Scoreboard scoreboard = source.getServer().getScoreboard();
        Team team = scoreboard.getTeam(name);
        if (team == null) team = scoreboard.addTeam(name);
        return team;
    }

    private static BlockPos findSafeFeet(ServerWorld world, double x, double z, int baseY) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        for (int radius = 0; radius <= 4; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int candidateX = bx + dx;
                    int candidateZ = bz + dz;
                    for (int offset = 8; offset >= -8; offset--) {
                        int y = baseY + offset;
                        if (y <= world.getBottomY() || y + 1 >= world.getBottomY() + world.getHeight()) continue;
                        BlockPos feet = new BlockPos(candidateX, y, candidateZ);
                        BlockPos head = feet.up();
                        BlockPos floor = feet.down();
                        BlockState feetState = world.getBlockState(feet);
                        BlockState headState = world.getBlockState(head);
                        BlockState floorState = world.getBlockState(floor);
                        if (!(feetState.isAir() && headState.isAir())) continue;
                        if (!world.getFluidState(feet).isEmpty() || !world.getFluidState(head).isEmpty()) continue;
                        if (!floorState.isSolidBlock(world, floor)) continue;
                        Block floorBlock = floorState.getBlock();
                        if (floorBlock == Blocks.MAGMA_BLOCK || floorBlock == Blocks.CAMPFIRE
                            || floorBlock == Blocks.SOUL_CAMPFIRE || floorBlock == Blocks.CACTUS
                            || floorBlock == Blocks.FIRE || floorBlock == Blocks.SOUL_FIRE
                            || floorBlock == Blocks.LAVA) continue;
                        return feet;
                    }
                }
            }
        }
        return null;
    }

    /** Select an unused name from the exact username pools used by normal bot spawns. */
    public static String randomAudienceName(MinecraftServer server) {
        List<String> available = new ArrayList<>();
        for (String name : ALL_NAMES) {
            if (server.getPlayerManager().getPlayer(name) != null) continue;
            if (BotManager.get(name) != null) continue;
            if (BotManager.pendingNames().stream().anyMatch(pending -> pending.equalsIgnoreCase(name))) continue;
            available.add(name);
        }
        if (available.isEmpty()) {
            throw new IllegalStateException("No unused names remain in the configured bot username pools.");
        }
        return available.get(ThreadLocalRandom.current().nextInt(available.size()));
    }

    private static List<String> pickNames(int count, String mode, Set<String> alreadyPicked) {
        List<String> preferred = new ArrayList<>();
        switch (mode.toLowerCase(Locale.ROOT)) {
            case "easy" -> preferred.addAll(EASY_NAMES);
            case "medium" -> preferred.addAll(MEDIUM_NAMES);
            case "hard", "nn" -> preferred.addAll(HARD_NAMES);
            default -> preferred.addAll(ALL_NAMES);
        }
        Collections.shuffle(preferred);
        List<String> selected = new ArrayList<>();
        for (String name : preferred) {
            if (selected.size() >= count) break;
            if (!alreadyPicked.add(name.toLowerCase(Locale.ROOT))) continue;
            if (BotManager.get(name) != null || BotManager.pendingNames().stream().anyMatch(n -> n.equalsIgnoreCase(name))
                || isOnline(name)) continue;
            selected.add(name);
        }
        if (selected.size() < count) {
            List<String> fallback = new ArrayList<>(ALL_NAMES);
            Collections.shuffle(fallback);
            for (String name : fallback) {
                if (selected.size() >= count) break;
                if (!alreadyPicked.add(name.toLowerCase(Locale.ROOT))) continue;
                if (BotManager.get(name) != null || BotManager.pendingNames().stream().anyMatch(n -> n.equalsIgnoreCase(name))
                    || isOnline(name)) continue;
                selected.add(name);
            }
        }
        return selected;
    }

    private static boolean isOnline(String name) {
        return BotManager.all().stream().anyMatch(bot -> bot.getName().getString().equalsIgnoreCase(name));
    }

    private static String difficultyFor(String mode) {
        return mode.equalsIgnoreCase("random")
            ? List.of("default", "easy", "medium", "hard", "nn", "smart").get(ThreadLocalRandom.current().nextInt(6))
            : mode.toLowerCase(Locale.ROOT);
    }

    private static boolean validMode(String mode) {
        return Set.of("default", "easy", "medium", "hard", "nn", "smart", "random").contains(mode.toLowerCase(Locale.ROOT));
    }

    private static void suggestKits(com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        builder.suggest("random");
        for (String kit : BotKitManager.names()) builder.suggest(kit);
    }

    private static void suggestModes(com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        builder.suggest("default");
        builder.suggest("easy");
        builder.suggest("medium");
        builder.suggest("hard");
        builder.suggest("nn");
        builder.suggest("smart");
        builder.suggest("random");
    }
}
