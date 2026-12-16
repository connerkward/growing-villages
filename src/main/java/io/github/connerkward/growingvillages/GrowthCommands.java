package io.github.connerkward.growingvillages;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import io.github.connerkward.growingvillages.GrowthModel.Rules;
import io.github.connerkward.growingvillages.GrowthModel.Site;
import io.github.connerkward.growingvillages.GrowthModel.State;
import io.github.connerkward.growingvillages.GrowthModel.Step;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.Locale;
import java.util.function.BiFunction;

/**
 * {@code /growingvillages}: {@code towns}, {@code status}, {@code sites} (anyone); {@code step}, {@code finish},
 * {@code freeze}, {@code resume}, {@code found <name> [pos]} (operators). Every town command takes an optional quoted town
 * id and otherwise acts on the town nearest the sender (within 160 blocks).
 */
final class GrowthCommands {
    private GrowthCommands() {}

    static void register() { NeoForge.EVENT_BUS.register(new GrowthCommands()); }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent e) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("growingvillages");
        root.then(Commands.literal("towns").executes(c -> towns(c.getSource())));
        town(root, "status", false, GrowthCommands::status);
        town(root, "sites", false, GrowthCommands::sites);
        town(root, "step", true, GrowthCommands::step);
        town(root, "finish", true, GrowthCommands::finish);
        town(root, "freeze", true, (src, t) -> freeze(src, t, true));
        town(root, "resume", true, (src, t) -> freeze(src, t, false));
        root.then(Commands.literal("found").requires(s -> s.hasPermission(2))
                .then(Commands.argument("name", StringArgumentType.string()).executes(c -> found(c.getSource(), StringArgumentType.getString(c, "name"), null))
                        .then(Commands.argument("pos", net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos())
                                .executes(c -> found(c.getSource(), StringArgumentType.getString(c, "name"),
                                        net.minecraft.commands.arguments.coordinates.BlockPosArgument.getLoadedBlockPos(c, "pos"))))));
        e.getDispatcher().register(root);
    }

    private static void town(LiteralArgumentBuilder<CommandSourceStack> root, String verb, boolean op, BiFunction<CommandSourceStack, Town, Integer> run) {
        var lit = Commands.literal(verb);
        if (op) lit.requires(s -> s.hasPermission(2));
        lit.executes(c -> withTown(c, null, run));
        lit.then(Commands.argument("id", StringArgumentType.string()).executes(c -> withTown(c, StringArgumentType.getString(c, "id"), run)));
        root.then(lit);
    }

    private static int withTown(CommandContext<CommandSourceStack> c, String id, BiFunction<CommandSourceStack, Town, Integer> run) {
        CommandSourceStack src = c.getSource();
        GrowthSavedData data = GrowthSavedData.get(src.getServer());
        Town t = id != null ? data.towns.get(id) : GrowingVillagesApi.nearest(data, src.getLevel().dimension().location().toString(), (int) src.getPosition().x, (int) src.getPosition().z, 160);
        if (t == null) { src.sendFailure(Component.literal(id != null ? "No such town: " + id : "No town within 160 blocks; pass a town id (see /growingvillages towns).")); return 0; }
        return run.apply(src, t);
    }

    private static int towns(CommandSourceStack src) {
        GrowthSavedData data = GrowthSavedData.get(src.getServer());
        src.sendSuccess(() -> Component.literal(data.towns.size() + " town(s)"), false);
        for (Town t : data.towns.values()) {
            State s = data.state(t.id());
            src.sendSuccess(() -> Component.literal(" - " + t.name() + " [" + t.id() + "] at " + t.x() + "," + t.z() + ", " + s.steps + " steps" + (s.frozen ? ", frozen" : "")), false);
        }
        return data.towns.size();
    }

    private static int status(CommandSourceStack src, Town t) {
        MinecraftServer server = src.getServer();
        State s = GrowthSavedData.get(server).state(t.id());
        Rules r = GrowthConfig.rules();
        double imp = GrowthGlue.importanceOf(server, t);
        double pts = s.points(r, imp);
        src.sendSuccess(() -> Component.literal(String.format(Locale.ROOT, "%s [%s]: %s, %.1f points (%d deliveries), tier %s, importance %.2f, %d steps, %d site(s), beds %d, residents %d, guards %d, built %s",
                t.name(), t.id(), s.frozen ? "frozen" : "growing", pts, s.deliveries, GrowthModel.tierFor(r, pts), imp, s.steps, s.sites.size(), s.beds, s.residents, s.guards, s.built)), false);
        return 1;
    }

    private static int step(CommandSourceStack src, Town t) {
        MinecraftServer server = src.getServer();
        GrowthSavedData data = GrowthSavedData.get(server);
        State s = data.state(t.id());
        if (s.frozen) { src.sendFailure(Component.literal(t.name() + " growth is frozen; resume it first.")); return 0; }
        Rules r = GrowthConfig.rules();
        Step step = GrowthModel.deliver(s, r, GrowthGlue.importanceOf(server, t), GrowthModel.defaultPool(), server.overworld().getGameTime());
        data.setDirty();
        if (step == null) { src.sendFailure(Component.literal(t.name() + ": no step left (tier filled out or razed).")); return 0; }
        src.sendSuccess(() -> Component.literal(t.name() + ": step " + step.addition().id() + ", a construction site is planned (laid on the next sweep)."), true);
        return 1;
    }

    private static int finish(CommandSourceStack src, Town t) {
        int n = GrowthBuilder.forceFinish(src.getServer(), t.id());
        src.sendSuccess(() -> Component.literal(t.name() + ": " + n + " laid site(s) marked finished."), true);
        return n;
    }

    private static int sites(CommandSourceStack src, Town t) {
        State s = GrowthSavedData.get(src.getServer()).state(t.id());
        long now = src.getServer().overworld().getGameTime();
        src.sendSuccess(() -> Component.literal(t.name() + ": " + s.sites.size() + " site(s), " + s.plots.size() + " finished plot(s), built " + s.built), false);
        for (Site x : s.sites)
            src.sendSuccess(() -> Component.literal(" - " + x.addition + (x.laid ? " laid " + (now - x.laidAt) + " ticks ago" : " planned (attempts " + x.attempts + ")")
                    + x.parts.stream().map(p -> " [" + p.template + " @ " + p.x + "," + p.floorY + "," + p.z + "]").reduce("", String::concat)), false);
        return 1;
    }

    private static int freeze(CommandSourceStack src, Town t, boolean freeze) {
        GrowthSavedData data = GrowthSavedData.get(src.getServer());
        data.state(t.id()).frozen = freeze;
        data.setDirty();
        src.sendSuccess(() -> Component.literal(t.name() + " growth " + (freeze ? "frozen." : "resumed.")), true);
        return 1;
    }

    private static int found(CommandSourceStack src, String name, net.minecraft.core.BlockPos at) {
        if (at == null && src.getEntity() == null) { src.sendFailure(Component.literal("Give a position or run this as a player.")); return 0; }
        net.minecraft.core.BlockPos pos = at != null ? at : src.getEntity().blockPosition();
        Town t = GrowingVillagesApi.registerCamp(src.getLevel(), pos, name);
        src.sendSuccess(() -> Component.literal("Camp " + t.name() + " [" + t.id() + "], style " + t.style()), true);
        return 1;
    }
}
