package io.mikaple.crythst.boost.client;

import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Optional nearest-N budget for display entities.
 *
 * <p>Display entities are individual entities and are not batched by the
 * terrain path, so thousands of them quickly dominate extraction and draw
 * submission. When enabled, only the nearest N display entities are extracted;
 * every other entity type is untouched. Disabled by default so all displays
 * remain visible unless the user opts in.</p>
 */
public final class ClientDisplayEntityBudget {
    private record Candidate(Entity entity, double distanceSqr) {
    }

    private static final Comparator<Candidate> FARTHEST_FIRST =
            Comparator.comparingDouble(Candidate::distanceSqr).reversed();

    /** {@code null} means no budget is active and every display is allowed. */
    private static Set<Entity> allowed;

    private ClientDisplayEntityBudget() {
    }

    public static void begin(ClientLevel level, Camera camera, Frustum frustum, int limit) {
        allowed = null;
        if (limit <= 0 || level == null) {
            return;
        }
        Vec3 cameraPos = camera.position();
        PriorityQueue<Candidate> nearest =
                new PriorityQueue<>(Math.max(1, limit + 1), FARTHEST_FIRST);
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof Display display)) {
                continue;
            }
            // Do not let off-screen displays consume the nearest-N budget.
            if (frustum != null && display.affectedByCulling()
                    && !frustum.isVisible(entity.getBoundingBox().inflate(1.0))) {
                continue;
            }
            double distanceSqr = entity.position().distanceToSqr(cameraPos);
            if (nearest.size() < limit) {
                nearest.add(new Candidate(entity, distanceSqr));
            } else if (distanceSqr < nearest.peek().distanceSqr()) {
                nearest.poll();
                nearest.add(new Candidate(entity, distanceSqr));
            }
        }

        Set<Entity> selected = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Candidate candidate : nearest) {
            selected.add(candidate.entity());
        }
        allowed = selected;
    }

    public static void end() {
        allowed = null;
    }

    public static boolean allows(Entity entity) {
        if (allowed == null || !(entity instanceof Display)) {
            return true;
        }
        return allowed.contains(entity);
    }
}
