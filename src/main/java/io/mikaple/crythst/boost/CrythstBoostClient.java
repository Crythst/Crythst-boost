package io.mikaple.crythst.boost;

import io.mikaple.crythst.boost.client.ClientAutoGpuTransform;
import io.mikaple.crythst.boost.client.ClientBlockEntityStateCache;
import io.mikaple.crythst.boost.client.ClientDisplayGroupBake;
import io.mikaple.crythst.boost.client.ClientDisplayModelCache;
import io.mikaple.crythst.boost.client.ClientGpuTransformProbe;
import io.mikaple.crythst.boost.client.ClientTextCache;
import io.mikaple.crythst.boost.client.ClientVulkanTransformProbe;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;

/** Client-only entrypoint for rendering-side optimisations. */
public final class CrythstBoostClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        BoostConfig config = BoostConfig.get();
        CrythstBoost.LOGGER.info(
                "Crythst Boost client culling: blockEntities={}, maxDistance={}, "
                        + "frustum={}, stateCache={}, typeBatching={}, "
                        + "globalMaxDistance={}, beTickDistance={}, "
                        + "entityCulling={}, entityTickDistance={}, "
                        + "textCache={}, textCacheSize={}, textCacheGlyphBudget={}, "
                        + "nameTagMaxDistance={}, signMaxDistance={}, signMaxCount={}, "
                        + "textGpuTransform={}, modelGpuTransform={}, displayGroupBake={}, "
                        + "displayGroupGpuBuffers={}",
                config.clientBlockEntityCulling,
                config.clientBlockEntityMaxDistance,
                config.clientBlockEntityFrustumCulling,
                config.clientBlockEntityStateCache,
                config.clientBlockEntityTypeBatching,
                config.clientGlobalBlockEntityMaxDistance,
                config.clientBlockEntityTickDistance,
                config.clientEntityCulling,
                config.clientEntityTickDistance,
                config.clientTextCache,
                config.clientTextCacheSize,
                config.clientTextCacheGlyphBudget,
                config.clientNameTagMaxDistance,
                config.clientSignMaxDistance,
                config.clientSignMaxCount,
                config.clientTextGpuTransform,
                config.clientModelGpuTransform,
                config.clientDisplayGroupBake,
                config.clientDisplayGroupGpuBuffers);

        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                new SimpleSynchronousResourceReloadListener() {
                    @Override
                    public Identifier getFabricId() {
                        return Identifier.fromNamespaceAndPath(CrythstBoost.MOD_ID,
                                "client_render_caches");
                    }

                    @Override
                    public void onResourceManagerReload(ResourceManager manager) {
                        ClientBlockEntityStateCache.clear();
                        ClientDisplayModelCache.clear();
                        ClientDisplayGroupBake.clear();
                        ClientTextCache.clear();
                    }
                });

        // Text from the previous world/server can never be prepared against the
        // next connection's font state; drop it when leaving a world.
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ClientTextCache.clear();
            ClientDisplayGroupBake.clear();
            ClientAutoGpuTransform.reset();
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) ->
                dispatcher.register(ClientCommands.literal("crythstboost_gputest")
                        .executes(context -> {
                            // Deliberately small: timestamp queries and readback
                            // block the render thread, so keep the debug hitch short.
                            ClientGpuTransformProbe.Result result =
                                    ClientGpuTransformProbe.run(256, 2048, 2);
                            if (result.passed()) {
                                context.getSource().sendFeedback(Component.literal(
                                        "GPU transform PASS: " + result.message()));
                                return 1;
                            }
                            context.getSource().sendError(Component.literal(
                                    "GPU transform FAIL: " + result.message()));
                            return 0;
                        })));

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) ->
                dispatcher.register(ClientCommands.literal("crythstboost_vkgputest")
                        .executes(context -> {
                            ClientVulkanTransformProbe.Result result =
                                    ClientVulkanTransformProbe.run(256, 2048, 2);
                            if (result.passed()) {
                                context.getSource().sendFeedback(Component.literal(
                                        "Vulkan GPU transform PASS: " + result.message()));
                                return 1;
                            }
                            context.getSource().sendError(Component.literal(
                                    "Vulkan GPU transform FAIL: " + result.message()));
                            return 0;
                        })));
    }
}
