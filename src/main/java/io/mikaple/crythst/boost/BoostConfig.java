package io.mikaple.crythst.boost;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Server configuration for Crythst Boost.
 *
 * <p>Defaults are chosen to preserve vanilla gameplay exactly. The air
 * fast-path and the persistent wire graph are enabled by default; both leave
 * block callbacks, support/shape handling and update ordering to vanilla.</p>
 */
public final class BoostConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    // Load at class-init time: RedstoneWireBlock construction (which chooses the
    // evaluator) happens before ModInitializer#onInitialize.
    private static volatile BoostConfig instance = load();

    /** Master switch. When false, every level keeps the vanilla updater. */
    public boolean enabled = true;
    /** Use the Rust engine. Disable to A/B test against vanilla. */
    public boolean nativeEngine = true;
    /**
     * Experimental: replace the O(chunks) {@code LevelTicks} container scan
     * with the native next-tick heap. Vanilla {@code LevelChunkTicks} remains
     * authoritative for order and persistence. Off by default until the
     * scheduled-tick parity suite is complete.
     */
    public boolean nativeScheduledTicks = false;
    /**
     * Skip neighbour/shape callbacks for positions whose state is air. Air's
     * vanilla {@code handleNeighborChanged} and {@code updateShape} are
     * provable no-ops, so this does not change update order or RNG use.
     */
    public boolean skipAirUpdates = true;
    /**
     * Skip updates whose target block's Java {@code neighborChanged} /
     * {@code updateShape} is the default no-op. Vanilla behaviour is unchanged;
     * global mixins injected into {@code BlockBehaviour} cannot be detected by
     * reflection, so disable this if such a mod is installed.
     */
    public boolean skipNoopBlockUpdates = false;
    /**
     * Optional override for the vanilla chained-update limit. {@code -1} uses
     * the value Minecraft passed to the level constructor (recommended).
     */
    public int maxChainedUpdatesOverride = -1;
    /** Log native failures with stack traces. */
    public boolean logEngineErrors = true;
    /** Extra per-level counters in `/crythstboost status`. */
    public boolean debugStats = false;
    /**
     * Use Rust for the exact seven-source second-order update order in the
     * default redstone-wire evaluator. Order and micro-timing are unchanged.
     */
    public boolean nativeWireSourceOrder = false;
    /**
     * Use the native section state mirror for the redstone-wire incoming-signal
     * calculation. Falls back to Java when any state/conductor is unknown.
     */
    public boolean nativeWireTarget = false;
    /**
     * Callback-level cache: skip a redstone-wire neighbourChanged when no
     * block write happened in its surrounding sections since the last one.
     */
    public boolean nativeWireCallbackCache = false;
    /**
     * Persistent incremental wire graph evaluator. It batches wire power
     * calculation in Rust while vanilla still owns support/shape callbacks.
     *
     * <p>Experimental. A simple lever → wire → lamp circuit can leave the wire
     * at power 0 because the flush path does not yet drive the target
     * notification correctly, so this is opt-in until the graph solver is
     * fixed. When disabled, the native neighbour engine alone still runs and
     * redstone behaves like vanilla.</p>
     */
    public boolean nativeWireGraph = false;
    /**
     * Explicit opt-in for the experimental wire graph. Without this flag the
     * graph is forced off even when an older config still says
     * {@code nativeWireGraph=true}, because the current flush/target path can
     * leave a simple lever → wire → lamp circuit at power 0.
     */
    public boolean allowExperimentalWireGraph = false;
    /**
     * Skip duplicate redstone-wire target recomputations when no block write
     * happened since the previous computation. Identical state write/order/
     * notification behaviour; only provable no-op recomputations are skipped.
     */
    public boolean cacheWireUpdates = false;
    /**
     * Experimental: solve a bounded wire component in Rust and batch-apply
     * power changes. Final states are intended to match vanilla, but the
     * interleaved callback micro-timing is not preserved. Off by default.
     */
    public boolean nativeWireNetwork = false;


    /**
     * Pre-warm the native section mirror when a Crythst world region becomes
     * active. This is inert when Crythst is not installed.
     */
    public boolean prewarmCrythstRegions = true;

    // ------------------------------------------------------------------
    // Client rendering
    // ------------------------------------------------------------------

    /**
     * Client-side block entity culling. It runs in addition to vanilla section
     * visibility and renderer view-distance checks.
     */
    public boolean clientBlockEntityCulling = true;
    /**
     * Hard cap for normal block entity extraction, in blocks. Renderers with a
     * shorter vanilla view distance keep their shorter distance. 0 disables
     * the cap. Lower values are more aggressive.
     */
    public int clientBlockEntityMaxDistance = 48;
    /**
     * Per-block-entity frustum culling. Sections are already frustum-culled,
     * but this also removes block entities outside the frustum near section
     * edges. A small safety margin is added for geometry that extends past the
     * block cell.
     */
    public boolean clientBlockEntityFrustumCulling = true;
    /**
     * Optional cap for block entities that vanilla renders globally (beacon
     * beams, end portals, ...). 0 keeps vanilla's per-renderer distance so
     * these important long-range effects are untouched.
     */
    public int clientGlobalBlockEntityMaxDistance = 0;
    /**
     * Reuse extracted render states for block entities whose renderer is
     * static (signs, banners, skulls, pots, shelves...). Base fields such as
     * light are refreshed every frame; the cache is invalidated when the block
     * entity changes and expires after the configured age.
     */
    public boolean clientBlockEntityStateCache = true;
    /** Maximum age of a cached block entity render state, in milliseconds. */
    public int clientBlockEntityStateCacheMillis = 2000;
    /**
     * Group block entity render states by type before submission. Minecraft's
     * 26.4.1 submit pipeline already batches the actual RenderTypes; this only
     * improves renderer/type locality during submission.
     */
    public boolean clientBlockEntityTypeBatching = true;
    /**
     * Optional client block-entity tick distance. 0 keeps vanilla ticking.
     * Positive values stop ticking block entities beyond this distance, which
     * saves animation work in large storage areas; 64 matches the default
     * block entity renderer view distance.
     */
    public int clientBlockEntityTickDistance = 64;

    /**
     * Client-side entity culling in addition to vanilla's frustum and
     * per-entity render-distance checks.
     */
    public boolean clientEntityCulling = true;
    /** Optional hard cap for all non-player entities; 0 keeps vanilla. */
    public int clientEntityMaxDistance = 0;
    /** Distance cap for dropped items. */
    public int clientItemEntityMaxDistance = 32;
    /** Distance cap for experience orbs. */
    public int clientExperienceOrbMaxDistance = 16;
    /** Distance cap for arrows and other projectiles. */
    public int clientProjectileMaxDistance = 48;
    /**
     * Stop client entity ticks beyond this distance. 0 keeps vanilla ticking.
     * Entities this far away are already beyond the configured render caps.
     */
    public int clientEntityTickDistance = 96;
    /**
     * Skip ticking display entities that are fully static: no pending render
     * state update and no active transformation/position interpolation. This
     * removes the per-tick cost of large display-built models without hiding
     * them.
     */
    public boolean clientSkipStaticDisplayEntityTicks = true;
    /**
     * Reuse resolved block-display models while the block state is unchanged.
     * Disable if a mod mutates display block models without replacing the state.
     */
    public boolean clientDisplayModelCache = true;
    /**
     * Remove coincident opposite faces from baked block models before they are
     * tessellated. Some modded models are built from many stacked cubes without
     * culling the faces between them, so the chunk mesher and block-model
     * feature renderers otherwise emit hidden interior geometry. The pass runs
     * once per baked model and is cached; it does not change the outer surface.
     */
    public boolean clientBlockModelFaceCull = true;
    /**
     * Experimental: bake static Axiom-style block-display ride trees into one
     * group-local mesh and replay it once per RenderType. Falls back to the
     * vanilla per-entity path for anything unsupported.
     */
    public boolean clientDisplayGroupBake = true;
    /** Minimum number of extracted displays before a group is baked. */
    public int clientDisplayGroupBakeMinMembers = 2;
    /**
     * Keep baked display group vertices/indices in persistent GPU buffers and
     * draw them with a custom entity-compatible pipeline instead of replaying
     * the mesh into the per-frame staged vertex buffer. Falls back to the CPU
     * replay path for unsupported render types or when this is disabled.
     */
    public boolean clientDisplayGroupGpuBuffers = true;
    /**
     * Experimental: build a voxel visibility grid for baked display groups and
     * drop faces whose outward side is completely enclosed/unreachable from
     * outside. Helps with solid display-built models (dense head mosaics) that
     * contain hidden interior entities or interior-facing faces.
     */
    public boolean clientDisplayGroupOcclusionCull = true;

    /** Cache prepared text layout/glyph lists for repeated text submissions. */
    public boolean clientTextCache = true;
    /**
     * Cheap CPU-side particle optimizations: reuse the per-particle facing
     * quaternion during extraction and cache the last particle-layer storage
     * lookup while building the render state. Does not cull or change particles.
     */
    public boolean clientParticleOptimizations = true;
    /** Maximum number of prepared text entries (outline cache uses a quarter). */
    public int clientTextCacheSize = 2048;
    /** Approximate total cached glyph budget across text entries. */
    public int clientTextCacheGlyphBudget = 32768;
    /**
     * Experimental: skip entity name-tag submission beyond this distance, in
     * blocks. Players are never culled. 0 keeps vanilla name-tag rendering.
     */
    public int clientNameTagMaxDistance = 48;
    /** Optional shorter render distance for sign/hanging-sign block entities. */
    public int clientSignMaxDistance = 0;
    /** Maximum visible sign block entities per frame; nearest are kept. 0 disables. */
    public int clientSignMaxCount = 1024;
    /**
     * Experimental Vulkan-only path: move the GUI/HUD text glyph position
     * transform from the CPU into an in-place GPU compute pass over the staged
     * GUI vertex buffer. Requires the RenderPearl Vulkan backend. Disabled on
     * OpenGL and all other backends. Default false: on GPU-bound scenes the
     * compute pass costs more than the CPU transform it replaces.
     */
    public boolean clientTextGpuTransform = false;
    /**
     * Experimental Vulkan-only path: move the world model position transform
     * (entities and model-based block entities submitted through
     * {@code ModelFeatureRenderer}) from the CPU into an in-place GPU compute
     * pass over the staged world vertex buffer. Requires the RenderPearl Vulkan
     * backend and is disabled on OpenGL and every other backend. Default false:
     * on GPU-bound scenes the compute pass costs more than the CPU transform it
     * replaces.
     */
    public boolean clientModelGpuTransform = false;
    /**
     * Opt-in automatic benchmark for the two GPU transform paths above. Disabled
     * by default; the A/B window is noisy and can misjudge on changing scenes.
     * When enabled, the governor measures frame time with the paths on and off
     * and keeps the faster choice, only ever below the configured toggles.
     */
    public boolean clientAutoGpuTransform = false;

    public static BoostConfig get() {
        return instance;
    }

    public static BoostConfig reload() {
        instance = load();
        return instance;
    }

    public BoostConfig save() {
        Path path = path();
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path)) {
                GSON.toJson(this, writer);
            }
        } catch (IOException e) {
            CrythstBoost.LOGGER.error("Could not save Crythst Boost config to {}", path, e);
        }
        return this;
    }

    private static BoostConfig load() {
        Path path = path();
        if (!Files.isRegularFile(path)) {
            BoostConfig defaults = new BoostConfig();
            defaults.save();
            return defaults;
        }
        try (Reader reader = Files.newBufferedReader(path)) {
            BoostConfig loaded = GSON.fromJson(reader, BoostConfig.class);
            if (loaded == null) {
                loaded = new BoostConfig();
            }
            loaded.applySafety();
            return loaded;
        } catch (Exception e) {
            CrythstBoost.LOGGER.error("Could not read Crythst Boost config from {}; using defaults", path, e);
            return new BoostConfig();
        }
    }

    /**
     * Forces known-broken experimental features off unless the operator
     * explicitly opted in. Existing configs that still carry
     * {@code nativeWireGraph=true} are covered here as well.
     */
    private void applySafety() {
        if (nativeWireGraph && !allowExperimentalWireGraph) {
            CrythstBoost.LOGGER.warn(
                    "nativeWireGraph is experimental and can break simple redstone wire circuits; "
                            + "forcing it off. Set allowExperimentalWireGraph=true to opt in.");
            nativeWireGraph = false;
        }
    }

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("crythst-boost.json");
    }

    public boolean isUsable() {
        return enabled && nativeEngine;
    }

    public boolean skipAirUpdates() {
        return skipAirUpdates;
    }

    public boolean skipNoopBlockUpdates() {
        return skipNoopBlockUpdates;
    }

    public int maxChainedUpdatesOverride() {
        return maxChainedUpdatesOverride;
    }
}
