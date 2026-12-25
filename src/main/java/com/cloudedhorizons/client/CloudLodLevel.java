package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudRegion;
import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.Config;
import com.cloudedhorizons.NoiseLayer;

/**
 * One LOD level of the clouds: a grid of voxels of one size, made of chunks ({@link CloudChunk}), with its textures.
 * The chunks share the textures, so faces are culled across chunk borders. The noise lies in tiles that move with the
 * regions ({@link CloudNoiseTiles}); a compute shader combines them into the voxels at the current morph time (see
 * {@link #update}), and {@link CloudMesh} turns the voxels into faces. The programs, the morph time and the GPU timers
 * are shared ({@link CloudRenderer}).
 */
final class CloudLodLevel {

    /**
     * Voxel size in blocks at level 0, which all sizes are measured in. Level L has voxels of VOXEL_SIZE * 2^L
     * blocks.
     */
    static final int VOXEL_SIZE = 8;
    /**
     * Field heights are rounded to 32 level-0 voxels so even level 3 has whole workgroups of four layers in
     * generate.comp.
     */
    static final int HEIGHT_STEP = 32;
    /** Maximum field height in level-0 voxels: the face encoding has eight bits for Y. */
    static final int MAX_HEIGHT_UNITS = 256;
    /**
     * Noise subtracted at the render distance and at a region's edge (see combine.comp): over
     * {@link Config#distanceFade} and the drop-off the clouds get holes that grow outwards until only scattered bits
     * are left.
     */
    private static final float THINNING = 1.5F;
    /** Bias outside a cloud type's extent: far below any cutoff and shell, so no cloud whatever the noise is. */
    private static final float EMPTY = -1000.0F;
    /** Share of {@link Config#distanceFade}, at its outer end, over which the opacity also fades out (see mesh.comp). */
    static final double DISTANCE_OPACITY_SHARE = 0.25D;
    /** Chunk size in voxels along X and Z; must match mesh.comp. Each chunk has its own lists and draw commands. */
    static final int CHUNK_SIZE = 32;
    /** Floats per region that mesh.vsh reads (see {@link #writeFaceRegions}). */
    static final int FACE_REGION_FLOATS = 6;
    /** Storage buffer binding of {@link #biasBuffer} in combine.comp. */
    private static final int BIAS_BINDING = 4;
    /** Storage buffer binding of {@link #cellBuffer} in combine.comp. */
    private static final int CELL_BINDING = 5;
    /** Voxel columns per side of a cell in {@link #cellBuffer}; must match combine.comp and mesh_select.comp. */
    static final int CELL = 8;

    /** The level: its voxels are 2^level level-0 voxels. */
    final int level;
    /**
     * Level size in voxels along X and Z, the same at every level: {@link Config#lodSize} chunks. A multiple of 8
     * (combine.comp's workgroup), and at most 1024: the mesher's workgroup is one row (SIZE in mesh.comp).
     */
    final int size;
    /** Chunks of the level: (size / {@link #CHUNK_SIZE})^2. */
    final int chunkCount;
    /** Voxel size in level-0 voxels and in blocks. */
    final int voxelUnits;
    final int voxelSize;
    /** Field height in level-0 voxels, shared by all levels. */
    final int heightUnits;
    /** Voxel layers: {@link #heightUnits} / voxel size. */
    final int layers;
    /**
     * World position of the level's minimum corner in blocks. The level follows the camera: its centre snaps to whole
     * pairs of its own chunks (see {@link #follow}).
     */
    int originX;
    int originZ;

    /** Set when a setting of the field changes; the noise is generated again before the field is drawn next. */
    private boolean dirty = true;
    /** Set when the level moved; the next {@link #update} combines the voxels again. */
    private boolean moved;
    /**
     * The camera (world blocks) and {@link Config#distanceFade} the voxels were last thinned for (see combine.comp);
     * they are combined again when the camera moves a voxel of this level away from it.
     */
    private double thinnedCameraX;
    private double thinnedCameraZ;
    private double thinnedFade = -1.0D;
    /**
     * The blend bands with the neighbouring levels, in blocks, by the larger of the X and Z distances to the camera
     * (set by {@link CloudRenderer} every frame, see mesh.comp). The level fades out over {@code blendOutWidth} up to
     * {@code blendOutEnd}, and fades in over {@code blendInWidth} from {@code blendInStart}. The coarsest level never
     * fades out, the finest never in.
     */
    double blendOutEnd;
    double blendOutWidth;
    double blendInStart;
    double blendInWidth;
    /**
     * The hole: the voxels (x0, z0, x1, z1) entirely inside {@link #blendInStart} around the camera, rounded inwards to
     * multiples of 8 like the generator's workgroups; empty for level 0. The finer level draws them alone, so they are
     * never read (see mesh.comp), and neither generated nor combined. It moves with the camera.
     */
    private int[] hole = new int[4];
    /** The regions of the last {@link #update}; null before the first. */
    private List<CloudRegion> regions;
    /**
     * The voxels of the level inside the regions' bounding rectangle at the last {@link #update} that changed the
     * voxels ({@link CloudRenderer#regionBounds}), in voxels (x0, z0) to (x1, z1) exclusive: those whose centre is
     * inside it. Only these are meshed; the others count as empty (see mesh.comp). Empty without regions.
     */
    private int regionX0;
    private int regionZ0;
    private int regionX1;
    private int regionZ1;
    /**
     * The same area rounded out to whole workgroups of combine.comp (8 x 8 columns): only these voxels are combined;
     * the rest of the textures is not written.
     */
    private int activeX0;
    private int activeZ0;
    private int activeX1;
    private int activeZ1;
    /** Voxel field, R8, layout (x, z, y). */
    private int voxelTexture;
    /**
     * Per column the cloud region it belongs to and its weight, R32UI, layout (x, z); written by resolve.comp right
     * before combine.comp reads it.
     */
    private int regionMapTexture;
    /**
     * Which layers of each cell of {@link #CELL} x {@link #CELL} columns have any cloud, and which are all opaque;
     * written by combine.comp with the voxels, for mesh_select.comp.
     */
    private final int cellBuffer = GL15.glGenBuffers();
    /** The noise the voxels are combined from. */
    private final CloudNoiseTiles tiles;
    /** Per uploaded cloud type and voxel layer what combine.comp adds to the noise (see {@link #uploadBias}). */
    private final int biasBuffer = GL15.glGenBuffers();
    /**
     * The regions of the last time the voxels were combined, in the order of {@link #regionMapTexture}'s indices (and
     * so of the faces' regions), and the tick it was at: where their fields lie is their offset then, snapped to this
     * level's voxels.
     */
    private List<CloudRegion> placedRegions = new ArrayList<>();
    private double placedTick;
    /** The level's chunks, in the mesher's chunk order (row by row along X). */
    private CloudChunk[] chunks;

    /** Creates the level's textures and chunks; needs a current GL 4.3 context (see {@link CloudRenderer}). */
    CloudLodLevel(int level, int size, int heightUnits) {
        this.level = level;
        this.size = size;
        this.heightUnits = heightUnits;
        chunkCount = (size / CHUNK_SIZE) * (size / CHUNK_SIZE);
        voxelUnits = 1 << level;
        voxelSize = VOXEL_SIZE * voxelUnits;
        layers = heightUnits / voxelUnits;
        if (heightUnits < HEIGHT_STEP || heightUnits > MAX_HEIGHT_UNITS || heightUnits % HEIGHT_STEP != 0
                || layers % 4 != 0) {
            throw new IllegalArgumentException(
                    "Invalid field height " + heightUnits + " for LOD level " + level
                            + ": needs 32..256 voxels in steps of 32 and whole workgroups of four layers");
        }
        originX = -size * voxelSize / 2;
        originZ = -size * voxelSize / 2;
        voxelTexture = createVoxelTexture();
        regionMapTexture = createRegionMapTexture();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, cellBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, cellBytes(), GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        tiles = new CloudNoiseTiles(layers, voxelUnits);
        chunks = createChunks();
    }

    private CloudChunk[] createChunks() {
        int chunksX = size / CHUNK_SIZE;
        CloudChunk[] result = new CloudChunk[chunkCount];
        for (int i = 0; i < chunkCount; i++) {
            int x = originX + i % chunksX * CHUNK_SIZE * voxelSize;
            int z = originZ + i / chunksX * CHUNK_SIZE * voxelSize;
            result[i] = new CloudChunk(x, 0, z, voxelSize);
        }
        return result;
    }

    private int createVoxelTexture() {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, texture);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL12.glTexImage3D(
                GL12.GL_TEXTURE_3D,
                0,
                GL30.GL_R8,
                size,
                size,
                layers,
                0,
                GL11.GL_RED,
                GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
        return texture;
    }

    private int createRegionMapTexture() {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL30.GL_R32UI,
                size,
                size,
                0,
                GL30.GL_RED_INTEGER,
                GL11.GL_UNSIGNED_INT,
                (ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        return texture;
    }

    /** Call after changing a setting that affects the voxel field: the noise is generated again. */
    void markDirty() {
        dirty = true;
    }

    /**
     * Moves the level so its centre is the multiple of two of its chunks nearest to the camera (world blocks). The
     * finer level snaps to single chunks of this one, so its area (this level's hole) is always made of whole voxels of
     * this level and inside it.
     * <p>
     * The textures are addressed by world voxel modulo the level size (see {@link #wrapX}), so the voxels that stay
     * inside the level keep their texels, and the ones that enter take the texels of the ones that left. The next
     * {@link #update} generates the noise tiles the entering area needs and combines the voxels.
     */
    void follow(double cameraX, double cameraZ) {
        int snap = 2 * CHUNK_SIZE * voxelSize;
        int halfWidth = size * voxelSize / 2;
        int x = (int) Math.round(cameraX / snap) * snap - halfWidth;
        int z = (int) Math.round(cameraZ / snap) * snap - halfWidth;
        if (x == originX && z == originZ) {
            return;
        }
        originX = x;
        originZ = z;
        chunks = createChunks();
        moved = true;
    }

    /** Sets the hole (see {@link #hole}) around the camera (world blocks). Returns whether it changed. */
    private boolean setHole(double cameraX, double cameraZ) {
        int[] old = hole;
        hole = new int[4];
        if (blendInStart > 0.0D) {
            double centreX = (cameraX - originX) / voxelSize;
            double centreZ = (cameraZ - originZ) / voxelSize;
            double half = blendInStart / voxelSize;
            hole[0] = (int) Math.ceil((centreX - half) / 8.0D) * 8;
            hole[1] = (int) Math.ceil((centreZ - half) / 8.0D) * 8;
            hole[2] = Math.max(hole[0], (int) Math.floor((centreX + half) / 8.0D) * 8);
            hole[3] = Math.max(hole[1], (int) Math.floor((centreZ + half) / 8.0D) * 8);
        }
        return !Arrays.equals(old, hole);
    }

    private static boolean isEmpty(int[] rect) {
        return rect[2] <= rect[0] || rect[3] <= rect[1];
    }

    private static int[] intersect(int[] a, int[] b) {
        return new int[] { Math.max(a[0], b[0]), Math.max(a[1], b[1]), Math.min(a[2], b[2]), Math.min(a[3], b[3]) };
    }

    /**
     * Rectangle {@code a} minus rectangle {@code b} (x0, z0, x1, z1), as up to four non-empty rectangles: above and
     * below the overlap the full width, beside it the overlap's rows.
     */
    private static List<int[]> subtract(int[] a, int[] b) {
        List<int[]> pieces = new ArrayList<>(4);
        if (isEmpty(a)) {
            return pieces;
        }
        int[] overlap = intersect(a, b);
        if (isEmpty(overlap)) {
            pieces.add(a);
            return pieces;
        }
        int[][] candidates = { { a[0], a[1], a[2], overlap[1] }, { a[0], overlap[3], a[2], a[3] },
                { a[0], overlap[1], overlap[0], overlap[3] }, { overlap[2], overlap[1], a[2], overlap[3] } };
        for (int[] piece : candidates) {
            if (!isEmpty(piece)) {
                pieces.add(piece);
            }
        }
        return pieces;
    }

    /**
     * Brings the level up to the client's ticks ({@code tick}) before it is drawn. The voxels are combined again when
     * anything they depend on changed: a setting, the regions, the clouds with the ticks ({@code morphed}), the level's
     * position, or the camera (world blocks). Only a setting needs new noise for all of the level, the others at most a
     * few tiles. Returns whether the voxels changed, so the mesh must be rebuilt.
     */
    boolean update(double tick, boolean morphed, List<CloudRegion> newRegions, double cameraX, double cameraZ) {
        boolean regionsChanged = !newRegions.equals(regions);
        // Also the same regions: their ages may count from a newer state (CloudRenderer.regionAgeAt).
        regions = newRegions;
        boolean holeChanged = setHole(cameraX, cameraZ);
        boolean thinningMoved = Math.abs(cameraX - thinnedCameraX) >= voxelSize
                || Math.abs(cameraZ - thinnedCameraZ) >= voxelSize
                || thinnedFade != Config.distanceFade;
        if (!dirty && !morphed && !moved && !regionsChanged && !holeChanged && !thinningMoved) {
            return false;
        }
        moved = false;
        thinnedCameraX = cameraX;
        thinnedCameraZ = cameraZ;
        thinnedFade = Config.distanceFade;
        if (dirty) {
            dirty = false;
            tiles.clear();
            uploadBias();
        }
        setRegionRects(tick);
        combine(tick);
        return true;
    }

    /** Sets the voxels inside the regions' bounds at the tick and the area to combine (see {@link #regionX0}). */
    private void setRegionRects(double tick) {
        // One voxel more on every side: the regions are placed at offsets rounded to whole voxels of this level.
        int[] bounds = CloudRenderer.regionBounds(regions, tick, voxelUnits);
        if (bounds == null) {
            regionX0 = 0;
            regionZ0 = 0;
            regionX1 = 0;
            regionZ1 = 0;
        } else {
            regionX0 = regionStart(bounds[0], originX);
            regionZ0 = regionStart(bounds[1], originZ);
            regionX1 = Math.max(regionX0, regionStart(bounds[2], originX));
            regionZ1 = Math.max(regionZ0, regionStart(bounds[3], originZ));
        }
        activeX0 = regionX0 / 8 * 8;
        activeZ0 = regionZ0 / 8 * 8;
        activeX1 = (regionX1 + 7) / 8 * 8;
        activeZ1 = (regionZ1 + 7) / 8 * 8;
    }

    /**
     * Writes what combine.comp adds to the noise, per uploaded cloud type and voxel layer: it depends only on the
     * height. The offsets of the noise layers whose band the voxel's centre is in, minus their fades and the cutoff.
     * <p>
     * Towards a band's bottom and top, the layer is lowered linearly by its range above 0, |multiplier| + max(offset,
     * 0), reached at the edge. The noise keeps its full contrast, so the surfaces follow it: a layer with a positive
     * offset gets an uneven top and bottom instead of a flat slab. Fading towards the layer's minimum (offset -
     * |multiplier|, 0 for offset 1) never took such a layer below 0, so it stayed a solid box; multiplying signed noise
     * by the fade kept its sign, leaving solid columns down to the field's bottom. A fade of 0 divides by the tiny
     * epsilon instead, which cuts the layer off flat at the band's edges.
     */
    private void uploadBias() {
        List<CloudType> types = new ArrayList<>(CloudRenderer.state.types.values());
        // At least one entry: an empty buffer cannot be bound.
        FloatBuffer biases = GLAllocation.createDirectFloatBuffer(Math.max(1, types.size() * layers));
        for (CloudType type : types) {
            for (int y = 0; y < layers; y++) {
                double centre = (y + 0.5D) * voxelUnits;
                if (centre < type.bottom() || centre > type.top()) {
                    biases.put(EMPTY);
                    continue;
                }
                double bias = -type.cutoff;
                for (NoiseLayer layer : type.noiseLayers) {
                    double aboveBottom = centre - layer.bottom;
                    double belowTop = layer.bottom + layer.height - centre;
                    if (aboveBottom < 0.0D || belowTop < 0.0D) {
                        continue;
                    }
                    double fade = Math.min(
                            aboveBottom / Math.max(layer.fadeBottom, 1e-6D),
                            belowTop / Math.max(layer.fadeTop, 1e-6D));
                    double range = Math.abs(layer.multiplier) + Math.max(layer.offset, 0.0D);
                    bias += layer.offset - (1.0D - Math.min(1.0D, fade)) * range;
                }
                biases.put((float) bias);
            }
        }
        biases.rewind();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, biasBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, biases, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    /**
     * The first voxel along an axis whose centre is at or past {@code edgeUnits}, clamped to the level; the level's
     * origin is in blocks. Voxel i's centre is at origin + (i + 0.5) * voxel size.
     */
    private int regionStart(int edgeUnits, int originBlocks) {
        double voxels = (double) (edgeUnits * VOXEL_SIZE - originBlocks) / voxelSize - 0.5D;
        return Math.max(0, Math.min(size, (int) Math.ceil(voxels)));
    }

    /** The voxels inside the regions' bounds in voxels (x0, z0, x1, z1), x1 and z1 exclusive; see mesh.comp. */
    int regionX0() {
        return regionX0;
    }

    int regionZ0() {
        return regionZ0;
    }

    int regionX1() {
        return regionX1;
    }

    int regionZ1() {
        return regionZ1;
    }

    /**
     * The texel of the level's voxel 0 along X and Z: the textures are addressed by world voxel modulo the level size,
     * so voxel i is at texel (i + wrap) mod size (see {@link #follow}).
     */
    int wrapX() {
        return Math.floorMod(originX / voxelSize, size);
    }

    int wrapZ() {
        return Math.floorMod(originZ / voxelSize, size);
    }

    /** The voxel texture, R8, layout (x, z, y), read by the mesher. */
    int voxelTexture() {
        return voxelTexture;
    }

    /** The region of each column, R32UI, layout (x, z), read by the mesher. */
    int regionMapTexture() {
        return regionMapTexture;
    }

    /**
     * Writes this level's 256 entries of {@link #FACE_REGION_FLOATS} floats for mesh.vsh, one per region index of the
     * faces; 0 for the unused indices and 255 (none):
     * <ul>
     * <li>The displacement (x, z) in blocks: how far the region is at the frame's tick (with the partial tick) beyond
     * where its field lies in the voxels (its offset when they were last combined, snapped to this level's voxels).
     * <li>Its cloud type's bottom and top in voxels above the field bottom, and its storminess: the darkening runs from
     * the bottom, fully dark, to the top, white (mesh.fsh). Then one unused.
     * </ul>
     */
    void writeFaceRegions(FloatBuffer buffer, double frameTick) {
        for (int i = 0; i < 256; i++) {
            CloudRegion region = i < placedRegions.size() ? placedRegions.get(i) : null;
            CloudType type = region == null ? null : CloudRenderer.state.types.get(region.typeId);
            if (type == null) {
                for (int j = 0; j < FACE_REGION_FLOATS; j++) {
                    buffer.put(0.0F);
                }
                continue;
            }
            double age = CloudRenderer.regionAgeAt(region, frameTick);
            double placedAge = CloudRenderer.regionAgeAt(region, placedTick);
            double fieldX = CloudRegionBuffer.snap(region.offsetXAt(placedAge), voxelUnits);
            double fieldZ = CloudRegionBuffer.snap(region.offsetZAt(placedAge), voxelUnits);
            buffer.put((float) ((region.offsetXAt(age) - fieldX) * VOXEL_SIZE));
            buffer.put((float) ((region.offsetZAt(age) - fieldZ) * VOXEL_SIZE));
            buffer.put((float) type.bottom()).put((float) type.top());
            buffer.put((float) type.storminess).put(0.0F);
        }
    }

    /**
     * How far, in this level's voxels, a face can be displaced (see {@link #writeFaceRegions}): half a voxel of
     * snapping, plus the motion of two ticks and of the ticks left out between remeshes, rounded up. Frustum culling
     * widens the boxes by it.
     */
    int displacementMargin() {
        if (regions == null) {
            return 0;
        }
        double ticks = 2.0D + CloudRenderer.ticksBetweenMeshes();
        return (int) Math.ceil(0.5D + CloudRenderer.maxRegionMotion(regions, ticks) / voxelUnits);
    }

    /** The level's chunks, in the mesher's chunk order (row by row along X). */
    CloudChunk[] chunks() {
        return chunks;
    }

    /** The marks of the level's cells, for mesh_select.comp. */
    int cellBuffer() {
        return cellBuffer;
    }

    /** Two bits per cell and layer, in whole words of 32 layers. */
    private long cellBytes() {
        int cells = size / CELL;
        return (long) cells * cells * ((layers + 31) / 32) * 8L;
    }

    /** GPU memory of the voxel texture (R8) and its cells, in bytes. */
    long voxelBytes() {
        return (long) size * size * layers + cellBytes();
    }

    /** GPU memory of the region map (R32UI), in bytes. */
    long regionMapBytes() {
        return 4L * size * size;
    }

    /** GPU memory of the noise tiles, in bytes: as many as the regions have needed so far. */
    long noiseBytes() {
        return tiles.bytes();
    }

    /** Frees the level's textures and buffers. */
    void delete() {
        GL11.glDeleteTextures(voxelTexture);
        GL11.glDeleteTextures(regionMapTexture);
        GL15.glDeleteBuffers(biasBuffer);
        GL15.glDeleteBuffers(cellBuffer);
        tiles.delete();
    }

    /**
     * Combines the voxels around the regions, except the hole, as they are at the tick: places the regions, generates
     * the noise tiles they need and do not have yet, and writes the region map and the voxels.
     */
    private void combine(double tick) {
        int[] area = { activeX0, activeZ0, activeX1, activeZ1 };
        List<CloudRegionBuffer.Placed> placed = CloudRegionBuffer
                .place(regions, CloudRenderer.typeIds, tick, voxelUnits);
        placedTick = tick;
        placedRegions = new ArrayList<>();
        for (CloudRegionBuffer.Placed region : placed) {
            placedRegions.add(region.region);
        }
        tiles.update(placed, area, hole, originX / voxelSize, originZ / voxelSize, size);
        List<int[]> pieces = subtract(area, hole);
        if (pieces.isEmpty()) {
            return;
        }
        CloudRenderer.COMBINE_TIMER.begin();
        CloudRenderer.regionBuffer.upload(placed);
        CloudRenderer.regionBuffer.bind();
        resolve(pieces);
        int program = CloudRenderer.combineProgram;
        tiles.bind(0);
        GL42.glBindImageTexture(2, voxelTexture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
        GL42.glBindImageTexture(4, regionMapTexture, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R32UI);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BIAS_BINDING, biasBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, CELL_BINDING, cellBuffer);
        GL20.glUseProgram(program);
        double noiseTime = CloudRenderer.noiseTime();
        GL20.glUniform2f(
                GL20.glGetUniformLocation(program, "uRotation"),
                (float) Math.cos(noiseTime),
                (float) Math.sin(noiseTime));
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uSoftness"), (float) CloudRenderer.state.softness);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uShellVoxels"), shellVoxels());
        GL20.glUniform2i(GL20.glGetUniformLocation(program, "uWrap"), wrapX(), wrapZ());
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uSize"), size);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uLayers"), layers);
        GL20.glUniform2f(
                GL20.glGetUniformLocation(program, "uFadeCentre"),
                (float) ((thinnedCameraX - originX) / voxelSize),
                (float) ((thinnedCameraZ - originZ) / voxelSize));
        GL20.glUniform1f(
                GL20.glGetUniformLocation(program, "uFadeEnd"),
                (float) Config.renderDistance / voxelUnits);
        GL20.glUniform1f(
                GL20.glGetUniformLocation(program, "uFadeWidth"),
                Math.max(1e-6F, (float) Config.distanceFade / voxelUnits));
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uThinning"), THINNING);
        dispatchColumns(program, pieces);
        // The voxels are read by the mesher through texelFetch, the cells by mesh_select.comp.
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_FETCH_BARRIER_BIT | GL43.GL_SHADER_STORAGE_BARRIER_BIT);
        tiles.unbind(0);
        GL42.glBindImageTexture(2, 0, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
        GL42.glBindImageTexture(4, 0, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R32UI);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BIAS_BINDING, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, CELL_BINDING, 0);
        CloudRenderer.regionBuffer.unbind();
        CloudRenderer.COMBINE_TIMER.end();
    }

    /** {@link Config#shellThickness} in the level's voxels: at least one, or 0 for no limit. */
    private float shellVoxels() {
        if (Config.shellThickness == 0) {
            return 0.0F;
        }
        return Math.max(1.0F, (float) Config.shellThickness / voxelUnits);
    }

    /** Writes the region map (see resolve.comp) for the given rectangles, with the regions as bound. */
    private void resolve(List<int[]> pieces) {
        int program = CloudRenderer.resolveProgram;
        GL42.glBindImageTexture(0, regionMapTexture, 0, false, 0, GL15.GL_WRITE_ONLY, GL30.GL_R32UI);
        GL20.glUseProgram(program);
        GL20.glUniform2i(GL20.glGetUniformLocation(program, "uWrap"), wrapX(), wrapZ());
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uSize"), size);
        GL20.glUniform2f(
                GL20.glGetUniformLocation(program, "uOriginUnits"),
                (float) originX / VOXEL_SIZE,
                (float) originZ / VOXEL_SIZE);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uVoxelUnits"), voxelUnits);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uDropOff"), (float) CloudRenderer.state.dropOff);
        dispatchColumns(program, pieces);
        // Read by combine.comp through imageLoad, and by the mesher through texelFetch.
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        GL42.glBindImageTexture(0, 0, 0, false, 0, GL15.GL_WRITE_ONLY, GL30.GL_R32UI);
    }

    /** Runs a program with one invocation per column over the given rectangles, all multiples of 8. */
    private static void dispatchColumns(int program, List<int[]> pieces) {
        int offset = GL20.glGetUniformLocation(program, "uOffset");
        for (int[] piece : pieces) {
            GL20.glUniform2i(offset, piece[0], piece[1]);
            GL43.glDispatchCompute((piece[2] - piece[0]) / 8, (piece[3] - piece[1]) / 8, 1);
        }
    }
}
