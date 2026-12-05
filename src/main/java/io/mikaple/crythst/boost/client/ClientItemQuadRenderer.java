package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Allocation-free equivalent of {@link VertexConsumer#putBakedQuad}.
 *
 * <p>The vanilla default allocates two {@code Vector3f} instances per vertex.
 * Item rendering submits many quads per frame, so those temporaries become a
 * measurable GC cost. The render thread is single-threaded, so one scratch
 * position and one scratch normal are enough.</p>
 */
public final class ClientItemQuadRenderer {
    private static final Vector3f POSITION = new Vector3f();
    private static final Vector3f NORMAL = new Vector3f();

    private ClientItemQuadRenderer() {
    }

    public static void putBakedQuad(VertexConsumer buffer, PoseStack.Pose pose,
                                    BakedQuad quad, QuadInstance instance) {
        Vector3fc normalVec = quad.direction().getUnitVec3f();
        Matrix4f matrix = pose.pose();
        Vector3f normal = pose.transformNormal(normalVec, NORMAL);
        int lightEmission = quad.materialInfo().lightEmission();

        for (int vertex = 0; vertex < 4; vertex++) {
            Vector3fc position = quad.position(vertex);
            long packedUv = quad.packedUV(vertex);
            int color = instance.getColor(vertex);
            int light = instance.getLightCoordsWithEmission(vertex, lightEmission);
            Vector3f pos = matrix.transformPosition(position, POSITION);
            buffer.addVertex(pos.x(), pos.y(), pos.z(), color,
                    UVPair.unpackU(packedUv), UVPair.unpackV(packedUv),
                    instance.overlayCoords(), light,
                    normal.x(), normal.y(), normal.z());
        }
    }
}
