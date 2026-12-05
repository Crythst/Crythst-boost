package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import io.mikaple.crythst.boost.mixin.client.DisplayTickStateAccessor;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Additional client-side entity culling on top of vanilla's frustum and
 * per-entity render-distance checks.
 *
 * <p>Players are never culled. Cheap or numerous entities (dropped items,
 * experience orbs and projectiles) get their own distance caps. A global cap
 * can be enabled for every non-player entity, but defaults to vanilla
 * behaviour because it is the most visible option.</p>
 */
public final class ClientEntityCulling {
    private static final long STATIC_CACHE_MILLIS = 200L;

    private record StaticCheck(double x, double y, double z, float yaw, float pitch,
                               long time, boolean result) {
    }

    private static final Map<Entity, StaticCheck> STATIC_CHECKS = new WeakHashMap<>();

    private ClientEntityCulling() {
    }

    public static boolean shouldCull(Entity entity, double camX, double camY, double camZ) {
        BoostConfig config = BoostConfig.get();
        if (!config.clientEntityCulling || entity instanceof Player) {
            return false;
        }
        if (entity.isRemoved()) {
            return true;
        }
        // Display entities are only subject to the optional global distance cap;
        // skip the item/orb/projectile checks and the distance math otherwise.
        if (entity instanceof Display && config.clientEntityMaxDistance <= 0) {
            return false;
        }

        double dx = entity.getX() - camX;
        double dy = entity.getY() - camY;
        double dz = entity.getZ() - camZ;
        double distanceSqr = dx * dx + dy * dy + dz * dz;

        if (config.clientEntityMaxDistance > 0
                && distanceSqr >= square(config.clientEntityMaxDistance)) {
            return true;
        }
        if (entity instanceof ItemEntity) {
            return distanceSqr >= square(config.clientItemEntityMaxDistance);
        }
        if (entity instanceof ExperienceOrb) {
            return distanceSqr >= square(config.clientExperienceOrbMaxDistance);
        }
        if (entity instanceof Projectile) {
            return distanceSqr >= square(config.clientProjectileMaxDistance);
        }
        return false;
    }

    /**
     * Whether a display entity can skip its tick entirely. Static displays
     * (including the many pieces of one detailed model) have nothing to update
     * until a synced-data change or an active interpolation is pending.
     */
    public static boolean shouldSkipStaticDisplayTick(Entity entity) {
        if (!BoostConfig.get().clientSkipStaticDisplayEntityTicks) {
            return false;
        }
        if (!(entity instanceof Display display)) {
            return false;
        }
        long now = Util.getMillis();
        StaticCheck cached = STATIC_CHECKS.get(display);
        if (cached != null && now - cached.time < STATIC_CACHE_MILLIS
                && cached.x == display.getX() && cached.y == display.getY()
                && cached.z == display.getZ() && cached.yaw == display.getYRot()
                && cached.pitch == display.getXRot()) {
            return cached.result;
        }
        // Axiom-style groups make displays ride each other, so a static group
        // root is a non-passenger vehicle. Skip it only when its entire
        // passenger tree is made of static displays.
        boolean result = isStaticDisplayTree(display);
        STATIC_CHECKS.put(display, new StaticCheck(display.getX(), display.getY(),
                display.getZ(), display.getYRot(), display.getXRot(), now, result));
        return result;
    }

    private static boolean isStaticDisplayTree(Display root) {
        ArrayDeque<Entity> stack = new ArrayDeque<>();
        stack.push(root);
        int visited = 0;
        while (!stack.isEmpty()) {
            Entity entity = stack.pop();
            if (++visited > 200_000) {
                return false;
            }
            if (!(entity instanceof Display display) || display.renderState() == null) {
                return false;
            }
            // Let a moved/rotated group tick once so old positions and passenger
            // positions are refreshed before skipping resumes.
            if (display.getX() != display.xOld || display.getY() != display.yOld
                    || display.getZ() != display.zOld
                    || display.getYRot() != display.yRotO
                    || display.getXRot() != display.xRotO) {
                return false;
            }
            if (!(display instanceof DisplayTickStateAccessor state)) {
                return false;
            }
            if (state.crythstboost$updateRenderState()
                    || state.crythstboost$updateStartTick()
                    || state.crythstboost$updateInterpolationDuration()
                    || display.getInterpolation().hasActiveInterpolation()) {
                return false;
            }
            int duration = state.crythstboost$activeInterpolationDuration();
            if (duration > 0
                    && display.tickCount - state.crythstboost$interpolationStartTick() < duration) {
                return false;
            }
            for (Entity passenger : display.getPassengers()) {
                stack.push(passenger);
            }
        }
        return true;
    }

    public static boolean shouldSkipTick(Entity entity) {
        BoostConfig config = BoostConfig.get();
        if (!config.clientEntityCulling || config.clientEntityTickDistance <= 0
                || entity instanceof Player) {
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level != entity.level()) {
            return true;
        }
        if (entity == minecraft.player.getVehicle()
                || entity.hasIndirectPassenger(minecraft.player)) {
            return false;
        }
        Vec3 cameraPos = minecraft.gameRenderer.mainCamera().position();
        double dx = entity.getX() - cameraPos.x;
        double dy = entity.getY() - cameraPos.y;
        double dz = entity.getZ() - cameraPos.z;
        return dx * dx + dy * dy + dz * dz >= square(config.clientEntityTickDistance);
    }

    private static double square(int value) {
        return value <= 0 ? Double.POSITIVE_INFINITY : (double) value * value;
    }
}
