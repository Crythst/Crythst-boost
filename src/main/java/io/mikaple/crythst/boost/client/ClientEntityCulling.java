package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;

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
