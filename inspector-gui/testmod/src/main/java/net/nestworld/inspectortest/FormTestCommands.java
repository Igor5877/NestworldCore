package net.nestworld.inspectortest;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ColorArgument;
import net.minecraft.commands.arguments.CompoundTagArgument;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.TimeArgument;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.commands.arguments.blocks.BlockStateArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.network.chat.Component;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.server.command.EnumArgument;

/** TEST ONLY. Every executes() just echoes what it parsed (the secret branch does not echo); nothing changes the world. */
@Mod("nwformtest")
public final class FormTestCommands {
    public enum Mode { FAST, SAFE, OFF }

    public FormTestCommands() {
        MinecraftForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> register(e.getDispatcher(), e.getBuildContext()));
    }

    private static int echo(CommandContext<CommandSourceStack> c, String what) {
        c.getSource().sendSuccess(() -> Component.literal("nwformtest " + what + ": " + c.getInput()), false);
        return 1;
    }

    static void register(CommandDispatcher<CommandSourceStack> d, CommandBuildContext ctx) {
        LiteralCommandNode<CommandSourceStack> root = d.register(Commands.literal("nwformtest")
                .executes(c -> echo(c, "root"))                                                  // executable intermediate node
                .then(Commands.literal("bool").then(Commands.argument("flag", BoolArgumentType.bool()).executes(c -> echo(c, "bool"))))
                .then(Commands.literal("int").then(Commands.argument("n", IntegerArgumentType.integer(1, 64)).executes(c -> echo(c, "int"))))
                .then(Commands.literal("double").then(Commands.argument("x", DoubleArgumentType.doubleArg(-1.5, 2.5)).executes(c -> echo(c, "double"))))
                .then(Commands.literal("word").then(Commands.argument("w", StringArgumentType.word()).executes(c -> echo(c, "word"))))
                .then(Commands.literal("phrase").then(Commands.argument("p", StringArgumentType.string()).executes(c -> echo(c, "phrase"))))
                .then(Commands.literal("greedy").then(Commands.argument("rest", StringArgumentType.greedyString()).executes(c -> echo(c, "greedy"))))
                .then(Commands.literal("player").then(Commands.argument("target", EntityArgument.player()).executes(c -> echo(c, "player"))))
                .then(Commands.literal("entities").then(Commands.argument("targets", EntityArgument.entities()).executes(c -> echo(c, "entities"))))
                .then(Commands.literal("pos").then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(c -> echo(c, "pos"))))
                .then(Commands.literal("vec").then(Commands.argument("v", Vec3Argument.vec3()).executes(c -> echo(c, "vec"))))
                .then(Commands.literal("dim").then(Commands.argument("dimension", DimensionArgument.dimension()).executes(c -> echo(c, "dim"))))
                .then(Commands.literal("block").then(Commands.argument("state", BlockStateArgument.block(ctx)).executes(c -> echo(c, "block"))))
                .then(Commands.literal("item").then(Commands.argument("item", ItemArgument.item(ctx)).executes(c -> echo(c, "item"))
                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 6400)).executes(c -> echo(c, "item+count")))))
                .then(Commands.literal("id").then(Commands.argument("id", ResourceLocationArgument.id()).executes(c -> echo(c, "id"))))
                .then(Commands.literal("time").then(Commands.argument("t", TimeArgument.time()).executes(c -> echo(c, "time"))))
                .then(Commands.literal("color").then(Commands.argument("c", ColorArgument.color()).executes(c -> echo(c, "color"))))
                .then(Commands.literal("uuid").then(Commands.argument("u", UuidArgument.uuid()).executes(c -> echo(c, "uuid"))))
                .then(Commands.literal("nbt").then(Commands.argument("tag", CompoundTagArgument.compoundTag()).executes(c -> echo(c, "nbt"))))
                .then(Commands.literal("mode").then(Commands.argument("m", EnumArgument.enumArgument(Mode.class)).executes(c -> echo(c, "mode"))))
                .then(Commands.literal("admin").requires(s -> s.hasPermission(4)).executes(c -> echo(c, "admin")))
                // INS-021 secret handling: the value must never reach the client's history (metadata declares it secret)
                .then(Commands.literal("secret").then(Commands.argument("code", StringArgumentType.word())
                        .executes(c -> { c.getSource().sendSuccess(() -> Component.literal("nwformtest secret: accepted (value not echoed)"), false); return 1; }))));
        d.register(Commands.literal("nwft").redirect(root));                                     // alias
        // INS-021 /reload test: this branch exists only while config/nwformtest-extra.txt exists when commands are
        // (re)registered (server start or /reload) — lets a test change the command SET with /reload
        if (java.nio.file.Files.exists(java.nio.file.Path.of("config", "nwformtest-extra.txt"))) {
            d.register(Commands.literal("nwformtest").then(Commands.literal("extra").executes(c -> echo(c, "extra"))));
        }
    }
}
