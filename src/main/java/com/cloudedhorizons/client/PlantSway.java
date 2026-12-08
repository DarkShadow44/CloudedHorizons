package com.cloudedhorizons.client;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.block.Block;
import net.minecraft.block.BlockDoublePlant;
import net.minecraft.block.BlockTallGrass;
import net.minecraft.world.IBlockAccess;

import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkVertexEncoder;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

import com.cloudedhorizons.CloudedHorizons;
import com.gtnewhorizons.angelica.rendering.celeritas.iris.BlockRenderContext;

import net.irisshaders.iris.api.v0.IrisApi;

/**
 * Tall grass, ferns and double plants sway in the {@link Wind}, in Angelica's Celeritas terrain renderer:
 * <ol>
 * <li>{@link #beginBlock} (MixinRenderBlocks) remembers, per meshing thread, which swaying plant is being drawn.</li>
 * <li>{@link #markQuad} (MixinAngelicaChunkBuildContext) stores each of its vertices' sway weight in the vertex
 * alpha, just before the quad goes into the chunk mesh.</li>
 * <li>{@link #patchShader} (MixinGlShader) adds plant_sway.glsl to the terrain vertex shader.</li>
 * <li>{@link #applyUniforms} (MixinDefaultChunkShaderInterface) sets the wind uniforms whenever a terrain program is
 * set up.</li>
 * </ol>
 * Not with a shader pack, which has its own terrain shaders (and may keep ambient occlusion in the vertex alpha).
 * The hooks target Angelica/Celeritas internals and are optional: if one does not apply, or the shader does not have
 * the expected structure, plants simply do not sway.
 */
public final class PlantSway {

    private static final int NONE = 0;
    private static final int SINGLE = 1;
    private static final int LOWER_HALF = 2;
    private static final int UPPER_HALF = 3;
    /** Sway weights are stored as vertex alpha 255 - weight * MAX_CODE; plant_sway.glsl decodes the same range. */
    private static final int MAX_CODE = 15;

    /** Per thread: kind, then the block's position within its chunk section. */
    private static final ThreadLocal<int[]> CURRENT = ThreadLocal.withInitial(() -> new int[4]);

    private static final String TERRAIN_SHADER = "block_layer_opaque";
    /** Identifiers of Celeritas' terrain shader that the patch relies on. */
    private static final String[] REQUIRED = { "void main()", "_vert_init();", "_vert_position", "_vert_color",
            "_material_params", "_material_alpha_cutoff", "u_RegionOffset", "_get_draw_translation(_draw_id)" };
    private static final String CALL = "\n    _vert_position += cloudedhorizons_sway("
            + "_vert_position + u_RegionOffset + _get_draw_translation(_draw_id));";
    private static final String[] UNIFORMS = { "cloudedhorizons_WindDir", "cloudedhorizons_WindSpeed",
            "cloudedhorizons_GustOffset", "cloudedhorizons_Time", "cloudedhorizons_GustA", "cloudedhorizons_GustB",
            "cloudedhorizons_GustC", "cloudedhorizons_GustCount" };
    /** Uniform locations per terrain program handle; cleared when a terrain shader is compiled. */
    private static final Map<Integer, int[]> LOCATIONS = new HashMap<>();
    private static boolean warned;

    private PlantSway() {}

    /** Called for every block that RenderBlocks draws, also on Angelica's chunk meshing threads. */
    public static void beginBlock(Block block, IBlockAccess access, int x, int y, int z) {
        int kind = NONE;
        if (block instanceof BlockTallGrass) {
            kind = SINGLE;
        } else if (block instanceof BlockDoublePlant) {
            kind = BlockDoublePlant.func_149887_c(access.getBlockMetadata(x, y, z)) ? UPPER_HALF : LOWER_HALF;
        }
        int[] current = CURRENT.get();
        current[0] = kind;
        current[1] = x & 15;
        current[2] = y & 15;
        current[3] = z & 15;
    }

    /**
     * Marks the quad's vertices if it belongs to the swaying plant drawn last on this thread. The position check keeps
     * quads of blocks that are not drawn through RenderBlocks (e.g. fluids) unmarked.
     */
    public static void markQuad(ChunkVertexEncoder.Vertex[] vertices, BlockRenderContext context) {
        int[] current = CURRENT.get();
        // Shader packs replace the terrain shader, and can keep ambient occlusion in the vertex alpha.
        if (current[0] == NONE || IrisApi.getInstance().isShaderPackInUse() || current[1] != context.localPosX
                || current[2] != context.localPosY || current[3] != context.localPosZ) {
            return;
        }
        for (ChunkVertexEncoder.Vertex vertex : vertices) {
            float height = Math.max(0.0F, Math.min(1.0F, vertex.y - context.localPosY));
            float weight;
            if (current[0] == SINGLE) {
                weight = height;
            } else if (current[0] == LOWER_HALF) {
                weight = 0.5F * height;
            } else {
                weight = 0.5F + 0.5F * height;
            }
            int code = Math.round(weight * MAX_CODE);
            if (code > 0) {
                vertex.color = (vertex.color & 0x00FFFFFF) | ((255 - code) << 24);
            }
        }
    }

    /** Returns the terrain vertex shader's source with plant sway added; other shaders are returned unchanged. */
    public static CharSequence patchShader(String name, CharSequence source) {
        if (name == null || !name.contains(TERRAIN_SHADER) || !name.endsWith(".vsh")) {
            return source;
        }
        String text = source.toString();
        for (String required : REQUIRED) {
            if (!text.contains(required)) {
                if (!warned) {
                    warned = true;
                    CloudedHorizons.LOG.warn("Plant sway disabled: terrain shader {} has no '{}'", name, required);
                }
                return source;
            }
        }
        LOCATIONS.clear();
        int main = text.indexOf("void main()");
        text = text.substring(0, main) + CloudRenderer.readShader("plant_sway.glsl") + "\n" + text.substring(main);
        int init = text.indexOf("_vert_init();", text.indexOf("void main()")) + "_vert_init();".length();
        return text.substring(0, init) + CALL + text.substring(init);
    }

    /** Sets the wind uniforms on the bound program if it is a patched terrain program. */
    public static void applyUniforms() {
        int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        if (program == 0) {
            return;
        }
        int[] locations = LOCATIONS.get(program);
        if (locations == null) {
            locations = new int[UNIFORMS.length];
            for (int i = 0; i < UNIFORMS.length; i++) {
                locations[i] = GL20.glGetUniformLocation(program, UNIFORMS[i]);
            }
            LOCATIONS.put(program, locations);
        }
        if (locations[0] < 0) {
            return;
        }
        GL20.glUniform2f(locations[0], Wind.dirX, Wind.dirZ);
        GL20.glUniform1f(locations[1], Wind.speed);
        GL20.glUniform2f(locations[2], Wind.gustAlong, Wind.gustAcross);
        GL20.glUniform1f(locations[3], Wind.time);
        // The gusts bend the grass where they pass.
        Gusts.upload(locations[4], locations[5], locations[6], locations[7]);
    }
}
