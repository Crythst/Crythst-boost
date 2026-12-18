package io.mikaple.crythst.boost;

import net.minecraft.server.permissions.PermissionCheck;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.arguments.IntegerArgument;
import io.mikaple.crythst.boost.nativebridge.NativeBridge;
import io.mikaple.crythst.boost.nativebridge.NativeEngine;
import io.mikaple.crythst.boost.nativebridge.NativeStats;
import io.mikaple.crythst.boost.nativebridge.NativeTickRegistry;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.Permissions;

import java.util.List;

/** `/crythstboost` diagnostics and runtime toggles. */
public final class CrythstBoostCommand {
    private CrythstBoostCommand() {
    }

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                register(dispatcher));
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("crythstboost")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .then(Commands.literal("status").executes(context -> status(context.getSource())))
                .then(Commands.literal("stats").executes(context -> stats(context.getSource())))
                .then(Commands.literal("selftest").executes(context -> selftest(context.getSource())))
                .then(Commands.literal("wiretest")
                        .executes(context -> wiretest(context.getSource(), 200))
                        .then(Commands.argument("cases", IntegerArgument.integer(1, 10_000))
                                .executes(context -> wiretest(context.getSource(),
                                        IntegerArgument.getInteger(context, "cases")))))
                .then(Commands.literal("wireworldtest")
                        .executes(context -> wireworldtest(context.getSource(), 50))
                        .then(Commands.argument("cases", IntegerArgument.integer(1, 1_000))
                                .executes(context -> wireworldtest(context.getSource(),
                                        IntegerArgument.getInteger(context, "cases")))))
                .then(Commands.literal("stress")
                        .executes(context -> stress(context.getSource(), 400))
                        .then(Commands.argument("ticks", IntegerArgument.integer(1, 20_000))
                                .executes(context -> stress(context.getSource(),
                                        IntegerArgument.getInteger(context, "ticks")))))
                .then(Commands.literal("reload").executes(context -> reload(context.getSource())))
                .then(Commands.literal("on").executes(context -> toggle(context.getSource(), true)))
                .then(Commands.literal("off").executes(context -> toggle(context.getSource(), false))));
    }

    private static int status(CommandSourceStack source) {
        BoostConfig config = BoostConfig.get();
        line(source, "Crythst Boost " + CrythstBoost.VERSION);
        line(source, "config: enabled=" + config.enabled
                + " native=" + config.nativeEngine
                + " skipAir=" + config.skipAirUpdates
                + " skipNoop=" + config.skipNoopBlockUpdates
                + " nativeScheduledTicks=" + config.nativeScheduledTicks
                + " maxChainedOverride=" + config.maxChainedUpdatesOverride);
        line(source, "native library: " + (NativeBridge.AVAILABLE ? "loaded" : "UNAVAILABLE")
                + (NativeBridge.AVAILABLE ? "" : " (" + NativeBridge.LOAD_ERROR + ")"));
        List<NativeEngine> engines = BoostServer.engines();
        line(source, "engines: " + engines.size()
                + " scheduledTickIndexes=" + NativeTickRegistry.attached());
        for (NativeEngine engine : engines) {
            ServerLevel level = engine.level();
            NativeStats stats = engine.stats();
            line(source, "  " + level.dimension().identifier()
                    + " sections=" + engine.sections().knownSections()
                    + " pushes=" + stats.pushes()
                    + " exec=" + stats.executed()
                    + " airSkipped=" + stats.skippedAir()
                    + " noopSkipped=" + stats.skippedNoop()
                    + " limitSkipped=" + stats.skippedLimit()
                    + " failed=" + engine.isFailed());
            if (config.debugStats) {
                line(source, "    depth=" + stats.maxDepth()
                        + " unknownSections=" + stats.unknownSections()
                        + " batches=" + stats.batches()
                        + " lastBatch=" + stats.lastBatch()
                        + " totalBatch=" + stats.totalBatch()
                        + " resets=" + stats.resets());
            }
        }
        return 1;
    }

    private static int stats(CommandSourceStack source) {
        NativeStats stats = BoostServer.aggregateStats();
        line(source, "Crythst Boost aggregate stats:");
        line(source, "  pushes=" + stats.pushes()
                + " executed=" + stats.executed()
                + " airSkipped=" + stats.skippedAir()
                + " noopSkipped=" + stats.skippedNoop()
                + " limitSkipped=" + stats.skippedLimit());
        line(source, "  maxDepth=" + stats.maxDepth()
                + " sections=" + stats.sections()
                + " unknownSections=" + stats.unknownSections()
                + " resets=" + stats.resets());
        line(source, "  batches=" + stats.batches()
                + " lastBatch=" + stats.lastBatch()
                + " totalBatch=" + stats.totalBatch());
        return 1;
    }

    private static int selftest(CommandSourceStack source) {
        ParitySelfTest.Result result = ParitySelfTest.run(source.getLevel());
        if (result.passed()) {
            line(source, "Crythst Boost selftest PASSED: " + result.message());
            return 1;
        }
        source.sendFailure(Component.literal("Crythst Boost selftest FAILED: " + result.message()));
        return 0;
    }

    private static int wiretest(CommandSourceStack source, int cases) {
        WireRandomTest.Result result = WireRandomTest.run(cases);
        if (result.passed()) {
            line(source, "Crythst Boost wiretest PASSED: " + result.message());
            return 1;
        }
        source.sendFailure(Component.literal("Crythst Boost wiretest FAILED: " + result.message()));
        return 0;
    }

    private static int wireworldtest(CommandSourceStack source, int cases) {
        WireWorldRandomTest.Result result = WireWorldRandomTest.run(source.getLevel(), cases);
        if (result.passed()) {
            line(source, "Crythst Boost wireworldtest PASSED: " + result.message());
            return 1;
        }
        source.sendFailure(Component.literal(
                "Crythst Boost wireworldtest FAILED: " + result.message()));
        return 0;
    }

    private static int stress(CommandSourceStack source, int ticks) {
        if (StressTest.isRunning()) {
            source.sendFailure(Component.literal("Crythst Boost stress test is already running"));
            return 0;
        }
        StressTest.start(source.getLevel(), ticks);
        line(source, "Crythst Boost stress test started for " + ticks + " ticks");
        return 1;
    }

    private static int reload(CommandSourceStack source) {
        BoostConfig.reload();
        BoostServer.reload(source.getServer());
        line(source, "Reloaded Crythst Boost config and reinstalled engines.");
        return status(source);
    }

    private static int toggle(CommandSourceStack source, boolean enabled) {
        if (enabled && !NativeBridge.AVAILABLE) {
            source.sendFailure(Component.literal(
                    "Crythst Boost native library is unavailable: " + NativeBridge.LOAD_ERROR));
            return 0;
        }
        BoostConfig config = BoostConfig.get();
        config.enabled = enabled;
        config.save();
        BoostConfig.reload();
        BoostServer.reload(source.getServer());
        line(source, "Crythst Boost " + (enabled ? "enabled" : "disabled") + ".");
        return 1;
    }

    private static void line(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }
}
